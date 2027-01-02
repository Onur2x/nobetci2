/* Nöbetçi PWA — sunucusuz sürüm.
 * Araçtaki uygulama uyarıları ücretsiz ntfy.sh kanalına yazar; bu panel aynı konuya
 * WebSocket ile abone olur, sayfa açıkken uyarıları canlı gösterir.
 * Not: Bu panel nöbet tutmaz, kameraya/SD karta erişmez; arka plan bildirimi ntfy uygulamasının işidir.
 */
(function () {
  'use strict';

  var NTFY = 'https://ntfy.sh';
  var WS_URL = 'wss://ntfy.sh';
  var HISTORY = '12h';
  var STALE_SEC = 75 * 60;
  var MAX_ALERTS = 40;

  var state = {
    topic: '',
    ws: null,
    reconnectTimer: null,
    reconnectDelay: 1000,
    connected: false,
    sound: localStorage.getItem('nobetci.sound') !== 'off',
    audio: null,
    seen: Object.create(null),
    alerts: [],
    active: false,
    lastActiveTime: 0,
    lastStop: 0,
    pendingTest: null
  };

  var $ = function (id) { return document.getElementById(id); };
  var els = {
    setup: $('setup'), dash: $('dash'), form: $('connectForm'), input: $('topicInput'),
    conn: $('conn'), statusDot: $('statusDot'), statusTitle: $('statusTitle'), statusSub: $('statusSub'),
    alerts: $('alerts'), empty: $('empty'), count: $('count'), btnSound: $('btnSound'),
    btnDisconnect: $('btnDisconnect'), toast: $('toast'), sub: $('sub'),
    btnTest: $('btnTest'), testResult: $('testResult')
  };

  // ----- yardımcılar -----

  function toast(text) {
    els.toast.textContent = text;
    els.toast.hidden = false;
    clearTimeout(toast._t);
    toast._t = setTimeout(function () { els.toast.hidden = true; }, 2600);
  }

  function rel(sec) {
    if (!sec) return '-';
    var d = Math.max(0, Math.floor(Date.now() / 1000 - sec));
    if (d < 60) return 'az önce';
    if (d < 3600) return Math.floor(d / 60) + ' dk önce';
    if (d < 86400) return Math.floor(d / 3600) + ' sa önce';
    return Math.floor(d / 86400) + ' gün önce';
  }

  function clock(sec) {
    if (!sec) return '';
    var dt = new Date(sec * 1000);
    var today = new Date();
    var sameDay = dt.toDateString() === today.toDateString();
    var hm = dt.toLocaleTimeString('tr-TR', { hour: '2-digit', minute: '2-digit' });
    return sameDay ? hm : dt.toLocaleDateString('tr-TR', { day: '2-digit', month: '2-digit' }) + ' ' + hm;
  }

  function parseTopic(raw) {
    var s = String(raw || '').trim();
    if (!s) return '';
    if (s.indexOf('#t=') >= 0) {
      s = s.slice(s.indexOf('#t=') + 3).split('&')[0];
    } else if (/^https?:\/\//i.test(s)) {
      try {
        var parts = new URL(s).pathname.split('/').filter(Boolean);
        s = parts.length ? parts[parts.length - 1] : '';
      } catch (e) { return ''; }
    }
    try { s = decodeURIComponent(s); } catch (e) { /* olduğu gibi */ }
    s = s.replace(/^\/+|\/+$/g, '').trim();
    if (!/^[A-Za-z0-9_-]{1,64}$/.test(s)) return '';
    return s;
  }

  function classify(m) {
    var t = String(m.title || '').toLocaleLowerCase('tr');
    if (t.indexOf('panel testi') >= 0) return 'test';
    if (t.indexOf('başladı') >= 0 || t.indexOf('basladi') >= 0) return 'start';
    if (t.indexOf('bitti') >= 0) return 'stop';
    if (t.indexOf('nöbet aktif') >= 0 || t.indexOf('nobet aktif') >= 0) return 'beat';
    if (t.indexOf('algılandı') >= 0 || t.indexOf('algilandi') >= 0) return 'alert';
    return 'info';
  }

  // ----- bağlantı -----

  function setConn(cls, text) {
    els.conn.className = 'pill ' + cls;
    els.conn.textContent = text;
  }

  function connect(topic) {
    disconnect(true);
    state.topic = topic;
    state.seen = Object.create(null);
    state.alerts = [];
    state.active = false;
    state.lastActiveTime = 0;
    state.lastStop = 0;
    state.connected = false;
    state.reconnectDelay = 1000;
    if (state.pendingTest) { clearTimeout(state.pendingTest.timer); state.pendingTest = null; }
    els.btnTest.disabled = false;
    els.btnTest.textContent = 'Canlılık testi';
    setTestResult('');
    localStorage.setItem('nobetci.topic', topic);
    if (location.hash !== '#t=' + topic) {
      try { history.replaceState(null, '', '#t=' + topic); } catch (e) { location.hash = 't=' + topic; }
    }
    els.setup.hidden = true;
    els.dash.hidden = false;
    els.empty.hidden = false;
    renderAlerts();
    renderStatus();
    setConn('wait', 'Bağlanıyor…');
    fetchHistory(topic);
    openSocket(topic);
  }

  function disconnect(silent) {
    state.topic = '';
    state.connected = false;
    clearTimeout(state.reconnectTimer);
    state.reconnectTimer = null;
    if (state.ws) {
      try { state.ws.onclose = null; state.ws.close(); } catch (e) { /* yok */ }
      state.ws = null;
    }
    if (!silent) {
      localStorage.removeItem('nobetci.topic');
      try { history.replaceState(null, '', location.pathname + location.search); } catch (e) { /* yok */ }
      els.dash.hidden = true;
      els.setup.hidden = false;
      els.input.value = '';
      setConn('off', 'Bağlı değil');
    }
  }

  function fetchHistory(topic) {
    fetch(NTFY + '/' + encodeURIComponent(topic) + '/json?poll=1&since=' + HISTORY, { cache: 'no-store' })
      .then(function (r) { if (!r.ok) throw new Error('HTTP ' + r.status); return r.text(); })
      .then(function (text) {
        if (state.topic !== topic) return;
        var lines = text.split('\n');
        for (var i = 0; i < lines.length; i++) {
          var line = lines[i].trim();
          if (!line) continue;
          try { handleMessage(JSON.parse(line), false); } catch (e) { /* atla */ }
        }
        renderAll();
      })
      .catch(function () { /* canlı akış yine de denenir */ });
  }

  function openSocket(topic) {
    if (state.topic !== topic) return;
    var ws;
    try {
      ws = new WebSocket(WS_URL + '/' + encodeURIComponent(topic) + '/ws');
    } catch (e) {
      scheduleReconnect(topic);
      return;
    }
    state.ws = ws;
    setConn('wait', 'Bağlanıyor…');

    ws.onopen = function () {
      if (state.ws !== ws) return;
      state.connected = true;
      state.reconnectDelay = 1000;
      setConn('ok', 'Canlı');
      els.sub.textContent = 'Canlı bağlı • ' + state.topic;
      renderStatus();
    };

    ws.onmessage = function (ev) {
      if (state.ws !== ws) return;
      var text = String(ev.data || '');
      var lines = text.split('\n');
      for (var i = 0; i < lines.length; i++) {
        var line = lines[i].trim();
        if (!line) continue;
        try { handleMessage(JSON.parse(line), true); } catch (e) { /* atla */ }
      }
    };

    ws.onerror = function () { try { ws.close(); } catch (e) { /* yok */ } };

    ws.onclose = function () {
      if (state.ws !== ws) return;
      state.ws = null;
      state.connected = false;
      scheduleReconnect(topic);
    };
  }

  function scheduleReconnect(topic) {
    if (state.topic !== topic) return;
    setConn('wait', 'Yeniden bağlanıyor…');
    els.sub.textContent = 'Bağlantı koptu, tekrar deneniyor…';
    renderStatus();
    clearTimeout(state.reconnectTimer);
    var delay = state.reconnectDelay;
    state.reconnectDelay = Math.min(30000, state.reconnectDelay * 2);
    state.reconnectTimer = setTimeout(function () { openSocket(topic); }, delay);
  }

  // ----- mesajlar -----

  function handleMessage(m, live) {
    if (!m || m.event !== 'message' || !m.id) return;
    if (state.seen[m.id]) return;
    state.seen[m.id] = true;

    var kind = classify(m);
    var t = Number(m.time) || Math.floor(Date.now() / 1000);

    if (kind === 'test') {
      var pt = state.pendingTest;
      if (live && pt && (!pt.nonce || String(m.message || '').indexOf(pt.nonce) >= 0)) finishLiveTest(true, m, '');
    }

    if (kind === 'start' || kind === 'beat' || kind === 'alert') {
      state.active = true;
      state.lastActiveTime = Math.max(state.lastActiveTime, t);
    } else if (kind === 'stop') {
      state.active = false;
      state.lastStop = Math.max(state.lastStop, t);
    }

    if (kind === 'alert' || kind === 'info' || kind === 'test') {
      state.alerts.unshift({
        id: m.id, kind: kind === 'alert' ? 'alert' : 'info', title: m.title || 'Nöbetçi', message: m.message || '',
        time: t, attachment: m.attachment || null
      });
      if (state.alerts.length > MAX_ALERTS) state.alerts.length = MAX_ALERTS;
      renderAlerts();
      if (live) {
        if (kind === 'alert') {
          toast((m.title || 'Uyarı').replace(/^Nobetci:\s*/i, ''));
          beep();
        }
      }
    }
    renderStatus();
  }

  // ----- arayüz -----

  function renderAll() {
    renderStatus();
    renderAlerts();
  }

  function renderStatus() {
    var cls = '', title = 'Durum bilinmiyor', sub = 'Araçta nöbet başlayınca burada görünür.';
    var now = Math.floor(Date.now() / 1000);
    var liveNote = state.connected
      ? 'Bağlantı canlı; araç canlılık sinyalini ~15 dk’da bir gönderir.'
      : 'Bağlantı şu an canlı değil (yeniden deneniyor).';
    if (state.active) {
      var age = now - state.lastActiveTime;
      if (age > STALE_SEC) {
        cls = 'stale';
        title = 'Durum belirsiz';
        sub = 'Araçtan ' + rel(state.lastActiveTime) + ' sinyal yok (son: ' + clock(state.lastActiveTime) + '). ' + liveNote;
      } else {
        cls = 'active';
        title = 'Nöbet aktif';
        sub = 'Araçtan son sinyal ' + rel(state.lastActiveTime) + ' (' + clock(state.lastActiveTime) + '). ' + liveNote;
      }
    } else if (state.lastStop) {
      cls = 'stopped';
      title = 'Nöbet bitti';
      sub = 'Bitiş: ' + clock(state.lastStop) + ' (' + rel(state.lastStop) + '). ' + liveNote;
    } else {
      sub = liveNote + ' Panel canlılığını "Canlılık testi" ile ölçebilirsin.';
    }
    els.statusDot.className = 'dot ' + cls;
    els.statusTitle.textContent = title;
    els.statusSub.textContent = sub;
  }

  /** Mesajdaki http(s) bağlantılarını (ör. konum haritası) tıklanabilir bağlantıya çevirir. */
  function linkify(el, text) {
    var re = /https?:\/\/[^\s<]+/g;
    var last = 0;
    var m;
    while ((m = re.exec(text))) {
      if (m.index > last) el.appendChild(document.createTextNode(text.slice(last, m.index)));
      var a = document.createElement('a');
      a.href = m[0];
      a.textContent = m[0];
      a.target = '_blank';
      a.rel = 'noopener';
      el.appendChild(a);
      last = m.index + m[0].length;
    }
    if (last < text.length) el.appendChild(document.createTextNode(text.slice(last)));
  }

  function renderAlerts() {
    var list = els.alerts;
    while (list.firstChild) list.removeChild(list.firstChild);

    var n = state.alerts.length;
    els.empty.hidden = n > 0;
    els.count.textContent = n ? n + ' kayıt' : '';

    for (var i = 0; i < n; i++) {
      var a = state.alerts[i];
      var li = document.createElement('li');
      li.className = 'alert ' + (a.kind === 'alert' ? 'alert-threat' : 'alert-status');

      if (a.attachment && a.attachment.url && /^image\//.test(a.attachment.type || 'image/jpeg')) {
        var thumb = document.createElement('div');
        thumb.className = 'thumb';
        var img = document.createElement('img');
        img.loading = 'lazy';
        img.alt = 'Uyarı fotoğrafı';
        img.src = a.attachment.url;
        img.addEventListener('error', function (e) {
          var box = e.currentTarget.parentNode;
          box.classList.add('broken');
          box.textContent = 'Görselin süresi dolmuş';
        });
        img.addEventListener('click', function (e) {
          var url = e.currentTarget.src;
          window.open(url, '_blank', 'noopener');
        });
        thumb.appendChild(img);
        li.appendChild(thumb);
      }

      var body = document.createElement('div');
      body.className = 'body';
      var t = document.createElement('div');
      t.className = 'title';
      t.textContent = a.title;
      var msg = document.createElement('div');
      msg.className = 'msg';
      linkify(msg, a.message || '');
      var time = document.createElement('div');
      time.className = 'time';
      time.textContent = clock(a.time) + ' • ' + rel(a.time);
      body.appendChild(t);
      if (a.message) body.appendChild(msg);
      body.appendChild(time);
      li.appendChild(body);
      list.appendChild(li);
    }
  }

  /** Tarayıcılar ses/titreşimi ilk dokunuşa kadar engeller; ilk dokunuşta kilidi aç. */
  function unlockAudio() {
    try {
      var Ctx = window.AudioContext || window.webkitAudioContext;
      if (!Ctx) return;
      state.audio = state.audio || new Ctx();
      if (state.audio.state === 'suspended') state.audio.resume();
    } catch (e) { /* yok */ }
  }

  function beep() {
    if (!state.sound) return;
    try {
      if (navigator.vibrate) {
        try { navigator.vibrate([260, 120, 260]); } catch (e) { /* dokunuş yoksa engellenir */ }
      }
      var Ctx = window.AudioContext || window.webkitAudioContext;
      if (!Ctx) return;
      state.audio = state.audio || new Ctx();
      var ctx = state.audio;
      if (ctx.state === 'suspended') ctx.resume();
      var t0 = ctx.currentTime;
      [0, 0.24].forEach(function (off, idx) {
        var osc = ctx.createOscillator();
        var gain = ctx.createGain();
        osc.type = 'sine';
        osc.frequency.value = idx === 0 ? 880 : 1175;
        gain.gain.setValueAtTime(0.0001, t0 + off);
        gain.gain.exponentialRampToValueAtTime(0.28, t0 + off + 0.02);
        gain.gain.exponentialRampToValueAtTime(0.0001, t0 + off + 0.19);
        osc.connect(gain);
        gain.connect(ctx.destination);
        osc.start(t0 + off);
        osc.stop(t0 + off + 0.21);
      });
    } catch (e) { /* ses yoksa sessiz devam */ }
  }

  function updateSoundButton() {
    els.btnSound.textContent = state.sound ? 'Ses: açık' : 'Ses: kapalı';
  }

  // ----- canlılık testi -----

  function setTestResult(text) {
    els.testResult.hidden = !text;
    els.testResult.textContent = text || '';
  }

  function finishLiveTest(ok, m, fallbackId) {
    var p = state.pendingTest;
    if (!p) return;
    clearTimeout(p.timer);
    state.pendingTest = null;
    var ms = Math.round((window.performance && performance.now ? performance.now() : Date.now()) - p.sentAt);
    if (ok) {
      els.btnTest.textContent = 'Canlılık testi';
      els.btnTest.disabled = false;
      setTestResult('Canlı — telefon → araç → panel turu ' + ms + ' ms sürdü; araç yanıtı canlı akıştan geldi (' + clock(Math.floor(Date.now() / 1000)) + ').');
      toast('Canlı test başarılı — araçtan canlı yanıt geldi');
    } else {
      els.btnTest.textContent = 'Canlılık testi';
      els.btnTest.disabled = false;
      setTestResult('İstek MQTT aktarıcısına gitti; araçtan yanıt gelmedi (15 sn). Araçta nöbet açık mı, uygulama çalışıyor ve araca internet geliyor mu? Araçta Nöbetçi ekranındaki "Panel köprüsü" satırı "bağlı (WSS/TCP)" olmalı; "Son Olaylar"da da bağlantı durumu yazar. Panelin kendi canlı bağlantısı: ' +
        (state.connected ? 'açık' : 'kapalı') + '.');
      toast('Canlı test başarısız: araçtan yanıt gelmedi');
    }
  }

  // ----- minimal MQTT yayıncısı (yalnızca test isteği göndermek için) -----

  function mqttString(s) {
    var b = new TextEncoder().encode(s);
    var out = new Uint8Array(2 + b.length);
    out[0] = (b.length >> 8) & 255;
    out[1] = b.length & 255;
    out.set(b, 2);
    return out;
  }

  function mqttVarInt(n) {
    var out = [];
    do {
      var d = n % 128;
      n = Math.floor(n / 128);
      if (n > 0) d |= 128;
      out.push(d);
    } while (n > 0);
    return out;
  }

  function mqttPacket(type, body) {
    var len = mqttVarInt(body.length);
    var out = new Uint8Array(1 + len.length + body.length);
    out[0] = type;
    out.set(len, 1);
    out.set(body, 1 + len.length);
    return out;
  }

  function concatBytes(a, b) {
    var o = new Uint8Array(a.length + b.length);
    o.set(a, 0);
    o.set(b, a.length);
    return o;
  }

  /** Ücretsiz genel MQTT aktarıcısı (broker.emqx.io) üzerinden araca tek yönlü "ping" yayınlar. */
  function mqttPublish(topic, payload) {
    return new Promise(function (resolve, reject) {
      var ws;
      try {
        ws = new WebSocket('wss://broker.emqx.io:8084/mqtt', 'mqtt');
      } catch (e) {
        reject(new Error('tarayıcı WebSocket açamadı'));
        return;
      }
      ws.binaryType = 'arraybuffer';
      var done = false;
      var timer = setTimeout(function () { finish(new Error('aktarıcıya bağlanılamadı')); }, 8000);
      function finish(err) {
        if (done) return;
        done = true;
        clearTimeout(timer);
        try { ws.close(); } catch (e) { /* yok */ }
        if (err) reject(err); else resolve();
      }
      ws.onopen = function () {
        // CONNECT: MQTT 3.1.1, clean session, keepalive 60 sn, rastgele istemci kimliği
        var body = concatBytes(
          new Uint8Array([0, 4, 77, 81, 84, 84, 4, 2, 0, 60]),
          mqttString('nobetci-pwa-' + Math.random().toString(36).slice(2, 10))
        );
        try { ws.send(mqttPacket(0x10, body)); } catch (e) { finish(new Error('bağlantı paketi gönderilemedi')); }
      };
      ws.onmessage = function (ev) {
        var b = new Uint8Array(ev.data);
        if (!b.length) return;
        var type = b[0] >> 4;
        if (type === 2) { // CONNACK
          if ((b[3] & 1) !== 0) { finish(new Error('aktarıcı bağlantıyı reddetti')); return; }
          try {
            ws.send(mqttPacket(0x30, concatBytes(mqttString(topic), new TextEncoder().encode(payload))));
          } catch (e) { finish(new Error('test isteği gönderilemedi')); return; }
          setTimeout(function () { finish(null); }, 250);
        }
      };
      ws.onerror = function () { finish(new Error('aktarıcıya erişilemedi')); };
      ws.onclose = function () { finish(new Error('aktarıcı bağlantıyı kapattı')); };
    });
  }

  function runLiveTest() {
    if (!state.topic) return;
    if (state.pendingTest) return;
    var sentAt = window.performance && performance.now ? performance.now() : Date.now();
    var nonce = Math.random().toString(36).slice(2, 10);
    var pending = { nonce: nonce, topic: state.topic, sentAt: sentAt, timer: null };
    state.pendingTest = pending;
    els.btnTest.disabled = true;
    els.btnTest.textContent = 'Test ediliyor…';
    setTestResult('Test isteği araca gönderiliyor…');
    pending.timer = setTimeout(function () {
      if (state.pendingTest === pending) finishLiveTest(false, null, '');
    }, 15000);

    mqttPublish('nobetci/cmd/' + state.topic, 'ping:' + nonce).then(function () {
      if (state.pendingTest === pending) setTestResult('İstek araca ulaştı; araç yanıtı canlı akıştan bekleniyor…');
    }, function (e) {
      if (state.pendingTest !== pending) return;
      clearTimeout(pending.timer);
      state.pendingTest = null;
      els.btnTest.disabled = false;
      els.btnTest.textContent = 'Canlılık testi';
      setTestResult('Test isteği araca iletilemedi (' + ((e && e.message) || 'ağ hatası') + '). Panelin kendi canlı bağlantısı: ' +
        (state.connected ? 'açık' : 'kapalı') + '. İnternetini kontrol et.');
    });
  }

  // ----- olaylar -----

  els.form.addEventListener('submit', function (ev) {
    ev.preventDefault();
    var topic = parseTopic(els.input.value);
    if (!topic) {
      toast('Konu adı geçersiz. Uygulamadaki bağlantıyı kopyalayıp yapıştır.');
      return;
    }
    els.input.blur();
    unlockAudio();
    connect(topic);
  });

  document.addEventListener('pointerdown', unlockAudio, { once: true });

  els.btnDisconnect.addEventListener('click', function () {
    if (state.pendingTest) { clearTimeout(state.pendingTest.timer); state.pendingTest = null; }
    els.btnTest.disabled = false;
    els.btnTest.textContent = 'Canlılık testi';
    setTestResult('');
    disconnect(false);
  });

  els.btnTest.addEventListener('click', runLiveTest);

  els.btnSound.addEventListener('click', function () {
    state.sound = !state.sound;
    localStorage.setItem('nobetci.sound', state.sound ? 'on' : 'off');
    updateSoundButton();
    if (state.sound) beep();
  });

  document.addEventListener('visibilitychange', function () {
    if (document.visibilityState === 'visible') renderAll();
  });

  window.addEventListener('hashchange', function () {
    var topic = parseTopic(location.hash);
    if (topic && topic !== state.topic) connect(topic);
  });

  // ----- başlangıç -----

  updateSoundButton();

  var initial = parseTopic(location.hash) || parseTopic(localStorage.getItem('nobetci.topic') || '');
  if (initial) {
    connect(initial);
  }

  setInterval(function () { renderStatus(); }, 30000);

  if ('serviceWorker' in navigator) {
    window.addEventListener('load', function () {
      navigator.serviceWorker.register('sw.js').catch(function () { /* çevrimdışı kabuk yoksa sorun değil */ });
    });
  }
})();
