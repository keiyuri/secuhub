// Phase 3 실시간 대시보드(#18/#1/#17) 클라이언트 — 순정 WebSocket API만 사용(별도 라이브러리 없음).
// 서버(DashboardPushService)가 5초마다 SUMMARY, 3초마다 새 ALERT를 보낸다.
(function () {
  'use strict';

  var currentSocket = null;
  var connectedAt = 0;

  // 랜선이 빠지는 식으로 끊기면 close가 오지 않아 화면이 새로 고칠 때까지 멈춘다. 서버는 5초마다 보내므로
  // 오래 조용하면 직접 끊는다 — close 처리기가 다시 연결한다.
  function closeIfSilent() {
    if (!currentSocket || Date.now() - Math.max(connectedAt, receivedAt) <= STALE_MS) return;
    var socket = currentSocket;
    currentSocket = null;
    socket.close();
  }

  function connect() {
    var protocol = location.protocol === 'https:' ? 'wss:' : 'ws:';
    var socket = new WebSocket(protocol + '//' + location.host + '/ws/dashboard');
    currentSocket = socket;
    connectedAt = Date.now();

    socket.addEventListener('open', function () { showLink(true); });
    socket.addEventListener('message', function (event) {
      var payload;
      try {
        payload = JSON.parse(event.data);
      } catch (e) {
        return;
      }
      if (payload.type === 'SUMMARY') {
        receivedAt = Date.now();
        if (payload.banner) banner = payload.banner;
        applySummary(payload);
        renderBanner();
      } else if (payload.type === 'ALERT') {
        showAlertModal(payload);
      }
    });

    // 재연결: 탭이 오래 열려있거나 서버 재기동 시 끊길 수 있어, 3초 후 재시도한다.
    socket.addEventListener('close', function () {
      showLink(false);
      setTimeout(connect, 3000);
    });
    socket.addEventListener('error', function () {
      socket.close();
    });
  }

  // 연결 상태는 색과 글자로 함께 보인다.
  function showLink(connected) {
    var pill = document.getElementById('rt-live');
    if (pill) {
      pill.textContent = connected ? '● 실시간' : '○ 재연결 중';
      pill.className = 'badge rounded-pill ' + (connected ? 'text-bg-success' : 'text-bg-warning');
    }
    var bar = document.getElementById('rt-reconnect');
    if (bar) bar.classList.toggle('d-none', connected);
  }

  // 읽지 못한 값(null)은 0이 아니라 "—"로 보여 준다. 같은 값이면 건드리지 않아 화면 낭독기가 되풀이해 읽지 않는다.
  function setText(id, value) {
    var el = document.getElementById(id);
    if (!el) return;
    var text = value === null || value === undefined ? '—' : countText(value);
    if (el.textContent !== text) el.textContent = text;
  }

  // 서버가 처음 그린 값(DisplayFormat.count)과 같은 모양이어야 갱신될 때 쉼표가 사라지지 않는다.
  function countText(value) {
    return typeof value === 'number' ? value.toLocaleString('en-US') : String(value);
  }

  function applySummary(payload) {
    var summary = payload.summary || {};
    var people = summary.people || {};
    setText('rt-online-count', summary.onlineGateCount);
    setText('rt-total-count', summary.totalGateCount);
    setText('rt-offline-count', summary.offlineGateCount);
    setText('rt-unresolved-count', summary.unresolvedErrorCount);
    setText('rt-traffic-count', summary.todayTrafficCount);
    setText('rt-people-in', people.inCount);
    setText('rt-people-out', people.outCount);
    setText('rt-people-remaining', people.remaining);

    renderTiles('rt-fault-stats', payload.faultStats, function (stat) {
      return tile(stat.name, stat.total) + '<div class="small ' +
        (stat.unresolved > 0 ? 'fw-bold text-danger' : 'text-body-secondary') + '">미해결 ' +
        escapeHtml(countText(stat.unresolved)) + '</div>';
    });
    renderTiles('rt-event-stats', payload.eventStats, function (stat) {
      return tile(stat.name, stat.count);
    });
    renderRows('rt-recent-errors', payload.recentErrors, 4, '최근 미해결 장애가 없습니다.', '목록을 읽지 못했습니다.', function (row) {
      return '<td class="text-nowrap"><span class="badge text-bg-danger">■ ' + escapeHtml(row.typeName) + '</span></td>' +
        cell(row.occurredAt, 'text-nowrap') + cell(placeOf(row)) + cell(row.description);
    });
    renderRows('rt-activities', payload.activities, 3, '최근 장애·이벤트가 없습니다.', '목록을 읽지 못했습니다.', function (row) {
      return cell(row.occurredAt, 'text-nowrap') + cell(placeOf(row)) +
        '<td><span class="badge ' + (row.fault ? 'text-bg-danger">장애' : 'text-bg-info">이벤트') + '</span> ' +
        escapeHtml(row.typeName) +
        (row.fault ? ' <span class="small text-body-secondary">' + (row.resolved ? '해결' : '미해결') + '</span>' : '') +
        (row.alarm ? ' <span class="small fw-bold">' + (row.resolved ? '해제' : '미해제') + '</span>' : '') + '</td>';
    });
    applySystem(payload.system, payload.recentErrors, summary.alarmLaneCount);
    fitLists();
  }

  // 목록은 5건 높이까지만 보이고 나머지는 스크롤한다. 긴 내용은 줄이 접혀 행 높이가 달라지므로
  // 고정 값이 아니라 다섯 번째 행의 아래 끝을 잰다.
  var VISIBLE_ROWS = 5;

  function fitLists() {
    ['rt-recent-errors', 'rt-activities'].forEach(function (id) {
      var body = document.getElementById(id);
      var box = body && body.closest('.rt-five');
      if (!box) return;
      var last = body.rows.length > VISIBLE_ROWS && body.rows[VISIBLE_ROWS - 1];
      // offsetHeight - clientHeight는 가로 스크롤바 몫이다. 빼면 다섯 번째 행이 가려진다.
      var height = last && last.offsetTop + last.offsetHeight + box.offsetHeight - box.clientHeight;
      if (height) box.style.setProperty('--rt-five-height', height + 'px');
      else box.style.removeProperty('--rt-five-height');
    });
  }

  function applySystem(system, errors, alarmLanes) {
    if (!system) return;
    var host = system.host || {};
    ['cpu', 'memory', 'disk'].forEach(function (name) {
      var value = host[name];
      var missing = value === null || value === undefined;
      setText('rt-host-' + name, missing ? null : value + '%');
      var arc = document.getElementById('rt-host-' + name + '-arc');
      if (arc) arc.setAttribute('stroke-dasharray', (missing ? 0 : value) + ' 100');
    });
    // 주의·경고 기준은 서버 설정을 따르므로 서버가 정한 단계만 반영한다.
    ['cpu', 'memory', 'disk'].forEach(function (name) {
      var level = system[name + 'Level'];
      var gauge = document.getElementById('rt-host-' + name + '-gauge');
      if (gauge) gauge.className = level ? 'rt-gauge rt-level-' + level : 'rt-gauge';
      var levelText = document.getElementById('rt-host-' + name + '-level');
      if (levelText) levelText.textContent = level === 'warning' ? '경고' : level === 'caution' ? '주의' : '';
    });
    setText('rt-clients', system.clients + ' / ' + system.maxClients);

    var problems = system.problems || [];
    var badge = document.getElementById('rt-problem-badge');
    if (badge) badge.classList.toggle('d-none', problems.length === 0);
    setText('rt-problem-badge', '문제 ' + problems.length + '건');
    setHtml('rt-problems', problems.length === 0
      ? '<li class="text-body-secondary">✓ 진행 중인 문제가 없습니다</li>'
      : problems.map(function (p) { return '<li>▲ ' + escapeHtml(p) + '</li>'; }).join(''));

    var alarms = alarmLanes > 0 ? ['▲ 화재·비상 ' + countText(alarmLanes) + '개 레인'] : [];
    var alerts = alarms.concat(problems.map(function (p) { return '▲ ' + p; })).concat((errors || []).map(function (row) {
      return '■ ' + row.occurredAt + ' ' + (row.deviceName || row.dtlIp) + ' ' + row.description;
    }));
    if (alerts.length === 0) alerts = ['✓ 새 알림이 없습니다'];
    setHtml('rt-ticker', alerts.map(function (a) { return '<span>' + escapeHtml(a) + '</span>'; }).join(''));
  }

  function tile(name, value) {
    return '<div class="small text-body-secondary">' + escapeHtml(name) + '</div>' +
      '<div class="fs-4 fw-semibold">' + escapeHtml(countText(value)) + '</div>';
  }

  function renderTiles(id, stats, toTile) {
    setHtml(id, !stats ? '<div class="text-danger">통계를 읽지 못했습니다.</div>'
      : stats.map(function (stat) { return '<div>' + toTile(stat) + '</div>'; }).join(''));
  }

  // DB에서 온 값은 신뢰할 수 없는 입력이므로 표에 넣는 값은 모두 escapeHtml을 거친다.
  function cell(value, className) {
    return '<td' + (className ? ' class="' + className + '"' : '') + '>' + escapeHtml(value) + '</td>';
  }

  function placeOf(row) {
    return (row.deviceName || row.dtlIp) + ' · 레인 ' + row.dtlLaneNo;
  }

  var renderedHtml = {};

  function renderRows(id, rows, columns, emptyText, failText, toCells) {
    var html;
    if (!rows) {
      html = '<tr><td colspan="' + columns + '" class="text-center text-danger">' + failText + '</td></tr>';
    } else if (rows.length === 0) {
      html = '<tr><td colspan="' + columns + '" class="text-center text-muted">' + emptyText + '</td></tr>';
    } else {
      html = rows.map(function (row) { return '<tr>' + toCells(row) + '</tr>'; }).join('');
    }
    setHtml(id, html);
  }

  // 같은 내용이면 그대로 둔다 — 5초마다 새로 그리면 글자 선택이 풀리고 알림 띠가 처음부터 다시 흐른다.
  function setHtml(id, html) {
    var el = document.getElementById(id);
    if (!el || renderedHtml[id] === html) return;
    renderedHtml[id] = html;
    el.innerHTML = html;
  }

  // ── 상태 배너와 수신 지연 ──────────────────────────────────────────
  // 서버는 5초마다 보낸다. 이 시간 넘게 오지 않으면 화면의 값을 현재 값으로 보이지 않게 한다.
  var STALE_MS = 30000;
  var BANNER_CLASS = { OK: 'text-bg-success', WARN: 'text-bg-warning', CRIT: 'text-bg-danger', UNKNOWN: 'text-bg-secondary' };
  var bannerEl = document.getElementById('rt-banner');
  var receivedAt = Date.now(); // 처음에는 서버가 페이지와 함께 그린 값의 시각이다.
  var banner = bannerEl && {
    level: bannerEl.getAttribute('data-level'),
    label: textOf('rt-banner-label'),
    detail: textOf('rt-banner-detail'),
  };

  function textOf(id) {
    var el = document.getElementById(id);
    return el ? el.textContent : '';
  }

  function renderBanner() {
    if (!bannerEl) return;
    var age = Math.max(0, Date.now() - receivedAt);
    var stale = age > STALE_MS;
    var shown = banner;
    if (stale) {
      // 마지막 값이 장애였다면 그대로 알린다. 정상·주의였던 값은 더 이상 믿을 수 없다.
      shown = banner.level === 'CRIT'
        ? { level: 'CRIT', label: banner.label, detail: '마지막 수신 값: ' + banner.detail }
        : { level: 'UNKNOWN', label: '◌ 확인 불가', detail: '새 값을 받지 못하고 있습니다. 아래 값은 마지막으로 받은 값입니다.' };
    }
    Object.keys(BANNER_CLASS).forEach(function (level) {
      bannerEl.classList.toggle(BANNER_CLASS[level], level === shown.level);
    });
    setText('rt-banner-label', shown.label);
    setText('rt-banner-detail', shown.detail);
    // 좁은 화면은 시각만 보이므로 문구와 경과 시간을 나눠 둔다.
    setText('rt-banner-updated', new Date(receivedAt).toLocaleTimeString('en-GB'));
    setText('rt-banner-age', '(' + Math.floor(age / 1000) + '초 전)');
    document.body.classList.toggle('rt-stale', stale);
  }

  function tick() {
    setText('rt-clock', new Date().toLocaleTimeString('en-GB'));
  }

  // #1 SR_F_GateControl(장애 알림 팝업) / #17 SR_F_Warning(화재 경고 팝업) — 리셋 실행은
  // GateControlApiController(/api/gate-control/reset, gate-control.html과 동일한 엔드포인트)를
  // 그대로 호출한다(2026-08-11 B3, 계획서 3절 C4). 화재 경보는 시스템 리셋(RESET_SYSTEM),
  // 모터 장애는 모터 리셋(RESET_MOTOR)으로 매핑한다 — 레거시 SR_F_Warning/GateControl의
  // 화재↔시스템 리셋, 모터 장애↔모터 리셋 대응과 동일하다. 그 외 장애(센서·서브보드)는 모터 리셋으로
  // 풀리지 않는데 모터만 움직이므로 버튼을 내놓지 않는다.
  // 팝업이 열려 있을 때 온 알림은 대기시킨다 — 덮어쓰면 화재 경고가 뒤의 장애 알림에 가려진다.
  var pendingAlerts = [];
  var currentAlert = null;
  var closing = false; // 닫히는 동안에는 bootstrap이 show()를 무시하므로 새 알림을 대기시킨다.

  function alertKey(payload) {
    return [payload.alertType, payload.gateKey, payload.dtlLaneNo].join('|');
  }

  function showAlertModal(payload) {
    var modal = document.getElementById('rt-alert-modal');
    if (!modal) return;
    // 같은 레인의 다른 장애 알림이 모터 장애 알림을 덮으면 리셋 버튼이 사라진다.
    var previous = [closing ? null : currentAlert].concat(pendingAlerts).filter(function (p) { return p && alertKey(p) === alertKey(payload); })[0];
    if (previous && previous.motorFault && !payload.motorFault) return;
    if (currentAlert && (closing || alertKey(currentAlert) !== alertKey(payload))) {
      pendingAlerts = pendingAlerts.filter(function (p) { return alertKey(p) !== alertKey(payload); });
      var isFire = payload.alertType === 'FIRE';
      if (closing || !isFire || currentAlert.alertType === 'FIRE') {
        if (isFire) pendingAlerts.unshift(payload); else pendingAlerts.push(payload);
        return;
      }
      // 열어 둔 장애 팝업 뒤에서 화재가 기다리지 않게 바로 바꾸고, 보던 장애는 화재를 닫으면 다시 보여 준다.
      pendingAlerts.unshift(currentAlert);
    }
    renderAlert(payload);
  }

  function renderAlert(payload) {
    currentAlert = payload;
    var isFire = payload.alertType === 'FIRE';
    var modalEl = document.getElementById('rt-alert-modal');
    if (!modalEl) return;
    modalEl.querySelector('.modal-title').textContent = isFire ? '화재·비상 경고' : '게이트 장애 알림';
    modalEl.querySelector('.modal-header').className = 'modal-header ' + (isFire ? 'bg-danger text-white' : 'bg-warning');
    // 팝업에서 리셋을 보내므로 어느 장치의 몇 번 레인인지 알 수 있어야 한다.
    var target = (payload.deviceName || payload.dtlIp || '-') + ' · 레인 ' + payload.dtlLaneNo;
    modalEl.querySelector('.rt-alert-device').textContent = target;
    modalEl.querySelector('.rt-alert-ip').textContent = payload.dtlIp || '-';
    modalEl.querySelector('.rt-alert-desc').textContent = payload.description || '-';
    modalEl.querySelector('.rt-alert-date').textContent = formatDate(payload.analDate) || '-';

    var resetBtn = modalEl.querySelector('.rt-alert-reset');
    if (resetBtn) {
      resetBtn.classList.toggle('d-none', !isFire && !payload.motorFault);
      // 리셋은 장비가 실제로 움직인다 — 한 번의 오클릭으로 나가지 않게 확인한다.
      resetBtn.onclick = function () {
        var message = isFire ? '시스템 리셋을 보냅니다. 리셋으로는 화재·비상이 해제되지 않습니다.' : '모터 리셋을 보냅니다. 게이트가 움직일 수 있습니다.';
        if (!window.confirm(target + '\n' + message + ' 계속하시겠습니까?')) return;
        sendResetCommand(payload, target);
      };
    }
    paintReset(payload);

    if (window.bootstrap && window.bootstrap.Modal) {
      window.bootstrap.Modal.getOrCreateInstance(modalEl).show();
    }
  }

  // 응답이 오기 전에 팝업이 다른 알림으로 바뀔 수 있다. 진행 상태를 알림에 적어 두고 그 알림이 보일 때만 그린다.
  function setReset(payload, sending, className, text) {
    payload.reset = { sending: sending, className: className, text: text };
    if (currentAlert === payload) paintReset(payload);
  }

  function paintReset(payload) {
    var state = payload.reset || { sending: false, className: '', text: '' };
    var resultEl = document.querySelector('#rt-alert-modal .rt-alert-result');
    if (resultEl) {
      resultEl.className = 'rt-alert-result small mt-2 ' + state.className;
      resultEl.textContent = state.text;
    }
    var resetBtn = document.querySelector('#rt-alert-modal .rt-alert-reset');
    if (resetBtn) {
      resetBtn.disabled = state.sending;
      resetBtn.textContent = state.sending ? '전송 중...' : '리셋 실행';
    }
  }

  function sendResetCommand(payload, target, reauthPassword, confirmMode) {
    if (!payload.gateKey || payload.dtlLaneNo === undefined || payload.dtlLaneNo === null) {
      setReset(payload, false, 'text-danger', '리셋 대상 정보가 없습니다.');
      return;
    }
    var csrfToken = document.querySelector('meta[name="_csrf"]');
    var csrfHeader = document.querySelector('meta[name="_csrf_header"]');
    var command = payload.alertType === 'FIRE' ? 'RESET_SYSTEM' : 'RESET_MOTOR';

    var headers = { 'Content-Type': 'application/x-www-form-urlencoded' };
    if (csrfToken && csrfHeader) headers[csrfHeader.content] = csrfToken.content;

    var body = { gateKey: payload.gateKey, dtlLaneNo: payload.dtlLaneNo, command: command };
    if (reauthPassword) body.reauthPassword = reauthPassword;
    if (confirmMode) body.confirmMode = 'true';
    var params = new URLSearchParams(body);

    setReset(payload, true, 'text-muted', '리셋 명령 전송 중...');

    fetch('/api/gate-control/reset', { method: 'POST', headers: headers, body: params.toString() })
      .then(function (res) { return res.json().then(function (b) { return { ok: res.ok, status: res.status, body: b }; }); })
      .then(function (r) {
        // securance.security.gate-control-reauth-required=true일 때 GateControlReauthInterceptor가
        // {reauthRequired:true}를 반환한다 — 비밀번호를 물어 한 번만 자동 재시도한다
        // (gate-tree.js sendResetWithReauth와 동일한 패턴). 이미 재시도한 요청(reauthPassword 전달됨)은
        // 다시 묻지 않고 실패를 그대로 보여준다 — 무한 프롬프트 반복을 막는다.
        if (r.body && r.body.reauthRequired && !reauthPassword) {
          setReset(payload, false, 'text-muted', '재인증하지 않아 리셋을 보내지 않았습니다.');
          var password = window.prompt(target + '\n게이트 제어 재인증 — 비밀번호를 입력하세요.');
          if (password) sendResetCommand(payload, target, password, confirmMode);
          return;
        }
        // 마지막 모드를 믿기 어려운 레인은 서버가 409로 막고 이유를 알려 준다 — 확인해야만 다시 보낸다.
        if (r.body && r.body.modeConfirmRequired && !confirmMode
            && window.confirm(target + '\n' + r.body.message + '\n\n그래도 리셋 명령을 보내시겠습니까?')) {
          sendResetCommand(payload, target, reauthPassword, true);
          return;
        }
        setReset(payload, false, r.ok ? 'text-success' : 'text-danger', '[' + r.status + '] ' + (r.body.message || ''));
      })
      .catch(function (err) {
        setReset(payload, false, 'text-danger', '요청 실패: ' + err);
      });
  }

  // yyyyMMddHHmm을 표와 같은 모양으로 바꾼다. 형식이 다르면 그대로 둔다.
  function formatDate(value) {
    return String(value || '').replace(/^(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})\d*$/, '$1-$2-$3 $4:$5');
  }

  function escapeHtml(value) {
    if (value === null || value === undefined) return '';
    return String(value)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  }

  if (bannerEl) {
    renderBanner();
    setInterval(function () { renderBanner(); closeIfSilent(); tick(); }, 1000);
    tick();
  }

  // 창 폭, 메뉴 접기, 글꼴 적용으로 줄바꿈이 달라지면 행 높이도 다시 잰다.
  fitLists();
  window.addEventListener('resize', fitLists);
  if (window.ResizeObserver) {
    var observer = new ResizeObserver(fitLists);
    ['rt-recent-errors', 'rt-activities'].forEach(function (id) {
      var body = document.getElementById(id);
      if (body) observer.observe(body);
    });
  }

  var alertModal = document.getElementById('rt-alert-modal');
  if (alertModal) {
    alertModal.addEventListener('hide.bs.modal', function () { closing = true; });
    alertModal.addEventListener('hidden.bs.modal', function () {
      closing = false;
      currentAlert = null;
      if (pendingAlerts.length) renderAlert(pendingAlerts.shift());
    });
    connect();
  }
})();
