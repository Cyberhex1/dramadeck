// DramaDeck TV player: runs on the site's episode pages inside the app.
// - Shows only the video, full height (player.css), and starts it without a click.
// - Takes remote-control commands from the app (play/pause, seek, next/previous episode).
// - Reports the episode and position back, so the app can save progress and resume later.
(() => {
  'use strict';
  if (window.top !== window) return;

  const root = document.documentElement;
  let port = null;
  try { port = browser.runtime.connectNative('browser'); } catch (e) { /* not in the app */ }
  const send = (m) => { try { if (port) port.postMessage(m); } catch (e) { /* page closing */ } };

  const parse = () => {
    const m = location.pathname.match(/\/series\/([^/]+)\/episode-(\d+)/);
    return m ? { slug: m[1], ep: parseInt(m[2], 10) } : null;
  };

  let info = { title: '', total: 0, movie: null };
  let resume = null;
  let lastUrl = '';
  let playNudgeAt = 0;
  let userPaused = false;
  let lastReport = 0;
  let endHandledFor = '';
  let fixTries = 0;
  let errorSent = false;
  const hooked = new WeakSet();

  if (parse()) root.classList.add('dd-tv');

  // ---- On-screen info ----
  let overlay = null;
  let hideTimer = 0;
  let centerTimer = 0;
  const el = (tag, cls, parent) => {
    const e = document.createElement(tag);
    if (cls) e.className = cls;
    if (parent) parent.appendChild(e);
    return e;
  };
  function ensureOverlay() {
    if (!overlay) {
      overlay = el('div', 'dd-hidden');
      overlay.id = 'dd-overlay';
      el('div', 'dd-center dd-hidden', overlay);
      const bottom = el('div', 'dd-bottom', overlay);
      el('div', 'dd-title', bottom);
      el('div', 'dd-sub', bottom);
      const bar = el('div', 'dd-bar', bottom);
      el('div', 'dd-fill', bar);
      const times = el('div', 'dd-times', bottom);
      el('span', 'dd-now', times);
      el('span', 'dd-dur', times);
    }
    // React may re-render the page and drop foreign nodes: put it back outside <body>.
    if (!overlay.isConnected) root.appendChild(overlay);
    return overlay;
  }
  const q = (sel) => ensureOverlay().querySelector(sel);
  const fmt = (s) => {
    if (!isFinite(s) || s < 0) s = 0;
    s = Math.floor(s);
    const mm = s >= 3600 ? Math.floor(s / 60 % 60) : Math.floor(s / 60);
    const head = s >= 3600 ? Math.floor(s / 3600) + ':' + String(mm).padStart(2, '0') : String(mm);
    return head + ':' + String(s % 60).padStart(2, '0');
  };
  // Watching as a movie: where this episode starts in the whole drama, and the drama's length.
  const movieClock = (ep, t) => {
    const m = info.movie;
    const starts = (m && m.starts) || [];
    const before = ep - 1 < starts.length ? starts[ep - 1] : (starts.length ? starts[starts.length - 1] : 0);
    return { t: before + t, d: (m && m.length) || 0 };
  };
  const video = () => document.querySelector('.player-stage video') || document.querySelector('video');

  function update() {
    const p = parse();
    const v = video();
    q('.dd-title').textContent = info.title || (p ? p.slug.replace(/-/g, ' ') : '');
    let t = v ? v.currentTime : 0;
    let d = v && isFinite(v.duration) ? v.duration : 0;
    if (info.movie && p) {
      q('.dd-sub').textContent = 'Watching as a movie';
      const c = movieClock(p.ep, t);
      t = c.t;
      d = c.d;
    } else {
      q('.dd-sub').textContent = p ? 'Episode ' + p.ep + (info.total ? ' of ' + info.total : '') : '';
    }
    q('.dd-fill').style.width = (d ? Math.min(100, (t / d) * 100) : 0) + '%';
    q('.dd-now').textContent = fmt(t);
    q('.dd-dur').textContent = d ? (info.movie ? 'about ' : '') + fmt(d) : '';
  }

  function showInfo(ms) {
    const o = ensureOverlay();
    update();
    o.classList.remove('dd-hidden');
    clearTimeout(hideTimer);
    const v = video();
    if (v && !v.paused) {
      hideTimer = setTimeout(() => {
        const vv = video();
        if (!vv || !vv.paused) o.classList.add('dd-hidden');
      }, ms || 3500);
    }
  }

  function flash(text, small, ms) {
    const c = q('.dd-center');
    c.textContent = text;
    if (small) {
      const s = document.createElement('small');
      s.textContent = small;
      c.appendChild(s);
    }
    c.classList.remove('dd-hidden');
    ensureOverlay().classList.remove('dd-hidden');
    clearTimeout(centerTimer);
    if (ms !== 0) centerTimer = setTimeout(() => c.classList.add('dd-hidden'), ms || 900);
  }
  const unflash = () => { if (overlay) q('.dd-center').classList.add('dd-hidden'); };
  // The bar shown before the video started has no timer yet: put it away once playback is going.
  function hideSoon() {
    if (!overlay || overlay.classList.contains('dd-hidden')) return;
    clearTimeout(hideTimer);
    hideTimer = setTimeout(() => {
      const vv = video();
      if (!vv || !vv.paused) overlay.classList.add('dd-hidden');
    }, 2500);
  }

  // ---- Episodes ----
  function goEpisode(n) {
    const p = parse();
    if (!p || n < 1 || (info.total && n > info.total)) return;
    if (info.movie) flash('Loading…', '', 0);
    else flash('Episode ' + n, info.title, 0);
    // The site's own buttons change episode without reloading the page, which is quicker.
    const label = n === p.ep + 1 ? 'Next episode' : n === p.ep - 1 ? 'Previous episode' : null;
    const btn = label && document.querySelector('.player-stage [aria-label="' + label + '"]');
    if (btn) {
      btn.click();
      setTimeout(() => {
        const now = parse();
        if (now && now.ep === p.ep) location.assign(location.pathname.replace(/episode-\d+/, 'episode-' + n));
      }, 2500);
    } else {
      location.assign(location.pathname.replace(/episode-\d+/, 'episode-' + n));
    }
  }

  function report(v, force) {
    const p = parse();
    if (!p || !v) return;
    const d = isFinite(v.duration) ? v.duration : 0;
    if (!force && (!d || v.currentTime < 1)) return;
    lastReport = Date.now();
    send({ type: 'progress', slug: p.slug, ep: p.ep, t: v.currentTime, d: d });
  }

  function onEnded() {
    const p = parse();
    const v = video();
    if (!p || endHandledFor === location.href) return;
    endHandledFor = location.href;
    report(v, true);
    if (info.total && p.ep >= info.total) {
      flash('The end', info.movie ? info.title : 'That was the last episode', 0);
      send({ type: 'finished', slug: p.slug, ep: p.ep });
      return;
    }
    if (!info.movie) flash('Next: episode ' + (p.ep + 1), info.title, 0);
    // The site usually moves on by itself; if it hasn't after a moment, do it.
    const from = location.href;
    setTimeout(() => { if (location.href === from) goEpisode(p.ep + 1); }, 2500);
  }

  function hook(v) {
    if (hooked.has(v)) return;
    hooked.add(v);
    v.addEventListener('ended', onEnded);
    v.addEventListener('playing', () => { userPaused = false; unflash(); hideSoon(); errorSent = false; fixTries = 0; });
    v.addEventListener('pause', () => { if (!v.ended) showInfo(); });
    v.addEventListener('waiting', () => flash('Loading…', '', 0));
    v.addEventListener('canplay', () => { if (!v.paused) unflash(); });
  }

  // The site's error panel ("Try again", "Another source", "Lower quality"): try each, then tell the app.
  function checkError() {
    const stage = document.querySelector('.player-stage');
    if (!stage) return;
    const buttons = Array.from(stage.querySelectorAll('button'));
    const find = (t) => buttons.find((b) => (b.textContent || '').trim().toLowerCase().startsWith(t));
    const retry = find('try again');
    if (!retry) return;
    const order = [retry, find('another source'), find('lower quality'), retry];
    if (fixTries < order.length) {
      const b = order[fixTries++] || retry;
      flash('Having trouble playing', 'Trying again…', 0);
      b.click();
    } else if (!errorSent) {
      errorSent = true;
      flash('This episode won’t play', 'Press Back, or try another episode', 0);
      const p = parse();
      send({ type: 'error', slug: p && p.slug, ep: p && p.ep });
    }
  }

  let firstShown = false;
  function onNavigated() {
    const p = parse();
    endHandledFor = '';
    fixTries = 0;
    errorSent = false;
    userPaused = false;
    if (!p) {
      root.classList.remove('dd-tv');
      return;
    }
    root.classList.add('dd-tv');
    send({ type: 'episode', slug: p.slug, ep: p.ep });
    // A movie runs on from one part to the next without announcing each one.
    if (info.movie) {
      if (!firstShown) { flash(info.title, '', 0); showInfo(4000); }
    } else {
      flash('Episode ' + p.ep, info.title, 0);
      showInfo(4000);
    }
    firstShown = true;
  }

  // ---- Finding the video for the app's own player (a hidden tab, mode "resolve") ----
  // The site's player is started muted; as soon as it asks for the episode's stream, the address
  // (and the subtitles, if any) go to the app, which plays it itself.
  let mode = null; // null until the app says: 'play' (this page plays) or 'resolve'
  let found = { href: '', urls: [], sub: '', at: 0, sentCount: 0, sentPlaying: false };
  try { performance.setResourceTimingBufferSize(2000); } catch (e) { /* not allowed */ }

  function resolveTick() {
    const p = parse();
    if (!p) return;
    if (found.href !== location.href) {
      found = { href: location.href, urls: [], sub: '', at: 0, sentCount: 0, sentPlaying: false };
    }
    const add = (u) => {
      if (found.urls.indexOf(u) >= 0) return;
      found.urls.push(u);
      found.at = Date.now();
    };
    const v = video();
    let playing = false;
    if (v) {
      v.muted = true;
      if (v.paused && Date.now() - playNudgeAt > 2500) {
        playNudgeAt = Date.now();
        const r = v.play();
        if (r && r.catch) r.catch(() => {});
      }
      const src = String(v.currentSrc || '');
      if (/^https?:/.test(src)) add(src);
      playing = v.currentTime > 0.3 && !v.paused;
    } else {
      const play = document.querySelector('.player-stage button[aria-label="Play"]');
      if (play && Date.now() - playNudgeAt > 2500) {
        playNudgeAt = Date.now();
        play.click();
      }
    }
    let entries = [];
    try { entries = performance.getEntriesByType('resource'); } catch (e) { /* none */ }
    for (const e of entries) {
      const n = String(e.name || '');
      if (!found.sub && /\.(srt|vtt)(\?|$)/i.test(n)) found.sub = n;
      if (/\.m3u8(\?|$)/i.test(n)) add(n);
    }
    // Every address the player tried goes to the app, which keeps the first one that answers.
    // Some players try a dead address first and move on, so new ones are sent as they appear,
    // and once the video really plays the app knows no better address is coming.
    if (!found.urls.length) return;
    const settled = found.sub || Date.now() - found.at > 1200;
    const fresh = found.urls.length > found.sentCount;
    if ((settled && fresh) || (playing && !found.sentPlaying)) {
      found.sentCount = found.urls.length;
      found.sentPlaying = found.sentPlaying || playing;
      send({ type: 'stream', slug: p.slug, ep: p.ep, urls: found.urls.slice().reverse(), sub: found.sub, playing: playing });
    }
  }

  // The site starts an episode with sound once Play is pressed, but the hidden tab may only play
  // silently, so the site's play() would be refused and the stream never asked for. Mute first.
  function muteBeforePlay() {
    try {
      const proto = window.wrappedJSObject.HTMLMediaElement.prototype;
      const original = proto.play;
      exportFunction(function () {
        try { this.muted = true; } catch (e) { /* not a media element */ }
        return original.call(this);
      }, proto, { defineAs: 'play' });
    } catch (e) { /* not in Firefox: nothing to do */ }
  }

  function stopVideo() {
    const v = video();
    if (!v) return;
    try { v.pause(); v.removeAttribute('src'); v.load(); } catch (e) { /* gone */ }
  }

  function tick() {
    if (mode === null) return;
    if (mode === 'resolve') return resolveTick();
    if (location.href !== lastUrl) {
      lastUrl = location.href;
      onNavigated();
    }
    const p = parse();
    if (!p) return;
    root.classList.add('dd-tv');
    ensureOverlay();
    const v = video();
    if (!v) {
      // Start the episode: the site shows a cover with a Play button first.
      const play = document.querySelector('.player-stage button[aria-label="Play"]');
      if (play && Date.now() - playNudgeAt > 2500) {
        playNudgeAt = Date.now();
        play.click();
      }
      checkError();
      return;
    }
    hook(v);
    // The site starts episodes muted (phones block sound until a tap); on the TV sound is always on.
    if (v.muted || v.volume < 1) {
      v.muted = false;
      v.volume = 1;
    }
    if (resume && resume.slug === p.slug && resume.ep === p.ep && v.readyState >= 1 && isFinite(v.duration)) {
      if (resume.t > 3 && resume.t < v.duration - 8) {
        v.currentTime = resume.t;
        flash('Resuming', info.movie ? 'at ' + fmt(movieClock(p.ep, resume.t).t) : 'Episode ' + p.ep + ' at ' + fmt(resume.t), 1500);
      }
      resume = null;
    }
    if (v.paused && !v.ended && !userPaused && v.readyState >= 2 && Date.now() - playNudgeAt > 2500) {
      playNudgeAt = Date.now();
      const r = v.play();
      if (r && r.catch) r.catch(() => {});
    }
    if (!v.paused && Date.now() - lastReport > 5000) report(v);
    if (!ensureOverlay().classList.contains('dd-hidden')) update();
    checkError();
  }

  // ---- Commands from the app (remote buttons) ----
  if (port) {
    port.onMessage.addListener((m) => {
      const v = video();
      switch (m && m.cmd) {
        case 'stop':
          stopVideo();
          break;
        case 'init':
          mode = m.mode || 'play';
          if (mode === 'resolve') { root.classList.remove('dd-tv'); muteBeforePlay(); setInterval(tick, 200); break; }
          info = { title: m.title || '', total: m.total || 0, movie: m.movie || null };
          resume = m.resume || null;
          if (overlay) update();
          break;
        case 'toggle':
          if (!v) break;
          if (v.paused) {
            userPaused = false;
            v.play().catch(() => {});
            flash('▶', '', 600);
            showInfo();
          } else {
            userPaused = true;
            v.pause();
            report(v, true);
            flash('❚❚', '', 0); // stays up while paused, so it's clear why nothing moves
            showInfo();
          }
          break;
        case 'seek':
          if (!v || !isFinite(v.duration)) break;
          v.currentTime = Math.max(0, Math.min(v.duration - 0.5, v.currentTime + m.by));
          {
            const p = parse();
            const c = info.movie && p ? movieClock(p.ep, v.currentTime) : { t: v.currentTime, d: v.duration };
            flash((m.by > 0 ? '+' : '−') + Math.abs(m.by) + 's', fmt(c.t) + ' / ' + fmt(c.d), 700);
          }
          showInfo();
          break;
        case 'restart':
          if (v) { v.currentTime = 0; showInfo(); }
          break;
        case 'next': {
          const p = parse();
          if (p) goEpisode(p.ep + 1);
          break;
        }
        case 'prev': {
          const p = parse();
          if (p) goEpisode(p.ep - 1);
          break;
        }
        case 'episode':
          goEpisode(m.n);
          break;
        case 'info':
          showInfo(5000);
          break;
        case 'movie':
          info.movie = m.movie || null;
          flash(info.movie ? 'Watching as a movie' : 'Watching episode by episode', info.movie ? '' : info.title, 1500);
          showInfo();
          break;
        case 'report':
          report(v, true);
          break;
      }
    });
  }

  setInterval(tick, 500);
  document.addEventListener('DOMContentLoaded', tick);
})();
