// Phase 3 실시간 대시보드(#18/#1/#17) 클라이언트 — 순정 WebSocket API만 사용(별도 라이브러리 없음).
// 서버(DashboardPushService)가 5초마다 SUMMARY, 3초마다 새 ALERT를 보낸다.
(function () {
  'use strict';

  function connect() {
    var protocol = location.protocol === 'https:' ? 'wss:' : 'ws:';
    var socket = new WebSocket(protocol + '//' + location.host + '/ws/dashboard');

    socket.addEventListener('message', function (event) {
      var payload;
      try {
        payload = JSON.parse(event.data);
      } catch (e) {
        return;
      }
      if (payload.type === 'SUMMARY') {
        applySummary(payload);
      } else if (payload.type === 'ALERT') {
        showAlertModal(payload);
      }
    });

    // 재연결: 탭이 오래 열려있거나 서버 재기동 시 끊길 수 있어, 3초 후 재시도한다.
    socket.addEventListener('close', function () {
      setTimeout(connect, 3000);
    });
    socket.addEventListener('error', function () {
      socket.close();
    });
  }

  function setText(id, value) {
    var el = document.getElementById(id);
    if (el) el.textContent = value;
  }

  function applySummary(payload) {
    var summary = payload.summary || {};
    setText('rt-online-count', summary.onlineGateCount);
    setText('rt-offline-count', summary.offlineGateCount);
    setText('rt-unresolved-count', summary.unresolvedErrorCount);
    setText('rt-traffic-count', summary.todayTrafficCount);

    var body = document.querySelector('#gateErrorsBody tbody');
    if (!body) return;
    var rows = payload.recentErrors || [];
    if (rows.length === 0) {
      body.innerHTML = '<tr><td colspan="4" class="text-center text-muted">최근 미해결 오류가 없습니다.</td></tr>';
      return;
    }
    // escapeHtml()로 모든 값을 이스케이프한 뒤에만 innerHTML에 대입한다(서버가 DB에서 읽어온
    // dtlIp/description 등은 신뢰할 수 없는 입력으로 취급).
    body.innerHTML = rows.map(function (row) {
      return '<tr><td>' + escapeHtml(maskIp(row.dtlIp)) + '</td><td>' + escapeHtml(row.description) +
        '</td><td>' + escapeHtml(row.analDate) + '</td><td>' + escapeHtml(row.resolveYn) + '</td></tr>';
    }).join('');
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

  function alertKey(payload) {
    return [payload.alertType, payload.dtlIp, payload.dtlLaneNo].join('|');
  }

  function showAlertModal(payload) {
    var modal = document.getElementById('rt-alert-modal');
    if (!modal) return;
    // 같은 레인의 다른 장애 알림이 모터 장애 알림을 덮으면 리셋 버튼이 사라진다.
    var previous = [currentAlert].concat(pendingAlerts).filter(function (p) { return p && alertKey(p) === alertKey(payload); })[0];
    if (previous && previous.motorFault && !payload.motorFault) return;
    if (currentAlert && alertKey(currentAlert) !== alertKey(payload)) {
      pendingAlerts = pendingAlerts.filter(function (p) { return alertKey(p) !== alertKey(payload); });
      // 화재는 장애보다 먼저 보여준다.
      if (payload.alertType === 'FIRE') pendingAlerts.unshift(payload); else pendingAlerts.push(payload);
      return;
    }
    renderAlert(payload);
  }

  function renderAlert(payload) {
    currentAlert = payload;
    var isFire = payload.alertType === 'FIRE';
    var modalEl = document.getElementById('rt-alert-modal');
    if (!modalEl) return;
    modalEl.querySelector('.modal-title').textContent = isFire ? '화재 경고' : '게이트 장애 알림';
    modalEl.querySelector('.modal-header').className = 'modal-header ' + (isFire ? 'bg-danger text-white' : 'bg-warning');
    modalEl.querySelector('.rt-alert-ip').textContent = maskIp(payload.dtlIp) || '-';
    modalEl.querySelector('.rt-alert-desc').textContent = payload.description || '-';
    modalEl.querySelector('.rt-alert-date').textContent = payload.analDate || '-';

    var resultEl = modalEl.querySelector('.rt-alert-result');
    if (resultEl) { resultEl.textContent = ''; resultEl.className = 'rt-alert-result small mt-2'; }

    var resetBtn = modalEl.querySelector('.rt-alert-reset');
    if (resetBtn) {
      resetBtn.classList.toggle('d-none', !isFire && !payload.motorFault);
      resetBtn.disabled = false;
      resetBtn.textContent = '리셋 실행';
      // 리셋은 장비가 실제로 움직인다 — 한 번의 오클릭으로 나가지 않게 확인한다.
      resetBtn.onclick = function () {
        var message = isFire ? '시스템 리셋을 보냅니다.' : '모터 리셋을 보냅니다. 게이트가 움직일 수 있습니다.';
        if (!window.confirm(message + ' 계속하시겠습니까?')) return;
        sendResetCommand(payload, resetBtn, resultEl);
      };
    }

    if (window.bootstrap && window.bootstrap.Modal) {
      window.bootstrap.Modal.getOrCreateInstance(modalEl).show();
    }
  }

  function sendResetCommand(payload, resetBtn, resultEl, reauthPassword, confirmMode) {
    if (!payload.dtlIp || payload.dtlLaneNo === undefined || payload.dtlLaneNo === null) {
      if (resultEl) { resultEl.className = 'rt-alert-result small mt-2 text-danger'; resultEl.textContent = '리셋 대상 정보가 없습니다.'; }
      return;
    }
    var csrfToken = document.querySelector('meta[name="_csrf"]');
    var csrfHeader = document.querySelector('meta[name="_csrf_header"]');
    var command = payload.alertType === 'FIRE' ? 'RESET_SYSTEM' : 'RESET_MOTOR';

    var headers = { 'Content-Type': 'application/x-www-form-urlencoded' };
    if (csrfToken && csrfHeader) headers[csrfHeader.content] = csrfToken.content;

    var body = { dtlIp: payload.dtlIp, dtlLaneNo: payload.dtlLaneNo, command: command };
    if (reauthPassword) body.reauthPassword = reauthPassword;
    if (confirmMode) body.confirmMode = 'true';
    var params = new URLSearchParams(body);

    resetBtn.disabled = true;
    resetBtn.textContent = '전송 중...';
    if (resultEl) { resultEl.className = 'rt-alert-result small mt-2 text-muted'; resultEl.textContent = '리셋 명령 전송 중...'; }

    fetch('/api/gate-control/reset', { method: 'POST', headers: headers, body: params.toString() })
      .then(function (res) { return res.json().then(function (b) { return { ok: res.ok, status: res.status, body: b }; }); })
      .then(function (r) {
        // securance.security.gate-control-reauth-required=true일 때 GateControlReauthInterceptor가
        // {reauthRequired:true}를 반환한다 — 비밀번호를 물어 한 번만 자동 재시도한다
        // (gate-tree.js sendResetWithReauth와 동일한 패턴). 이미 재시도한 요청(reauthPassword 전달됨)은
        // 다시 묻지 않고 실패를 그대로 보여준다 — 무한 프롬프트 반복을 막는다.
        if (r.body && r.body.reauthRequired && !reauthPassword) {
          resetBtn.disabled = false;
          resetBtn.textContent = '리셋 실행';
          var password = window.prompt('게이트 제어 재인증 — 비밀번호를 입력하세요.');
          if (password) sendResetCommand(payload, resetBtn, resultEl, password, confirmMode);
          return;
        }
        // 마지막 모드를 믿기 어려운 레인은 서버가 409로 막고 이유를 알려 준다 — 확인해야만 다시 보낸다.
        if (r.body && r.body.modeConfirmRequired && !confirmMode
            && window.confirm(r.body.message + '\n\n그래도 리셋 명령을 보내시겠습니까?')) {
          sendResetCommand(payload, resetBtn, resultEl, reauthPassword, true);
          return;
        }
        if (resultEl) {
          resultEl.className = 'rt-alert-result small mt-2 ' + (r.ok ? 'text-success' : 'text-danger');
          resultEl.textContent = '[' + r.status + '] ' + (r.body.message || '');
        }
        resetBtn.disabled = false;
        resetBtn.textContent = '리셋 실행';
      })
      .catch(function (err) {
        if (resultEl) { resultEl.className = 'rt-alert-result small mt-2 text-danger'; resultEl.textContent = '요청 실패: ' + err; }
        resetBtn.disabled = false;
        resetBtn.textContent = '리셋 실행';
      });
  }

  function escapeHtml(value) {
    if (value === null || value === undefined) return '';
    return String(value)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  }

  // 대시보드 표시 전용 IP 마스킹(gate-tree.js maskIp/securance-common IpMaskingUtil.leftMask(hide=1)과
  // 동일한 규칙) — 대역(앞 옥텟)을 가리고 장비 식별용 뒤 옥텟은 남긴다. sendResetCommand는 payload.dtlIp
  // 원본을 그대로 쓰므로 마스킹은 화면 표시(테이블/모달 텍스트)에만 영향을 준다.
  var IP_MASK_REGEX = /^\d{1,3}\.((?:\d{1,3}\.){2}\d{1,3})$/;
  function maskIp(ip) {
    if (!ip) return ip;
    return String(ip).replace(IP_MASK_REGEX, '*.$1');
  }

  var alertModal = document.getElementById('rt-alert-modal');
  if (alertModal) {
    alertModal.addEventListener('hidden.bs.modal', function () {
      currentAlert = null;
      if (pendingAlerts.length) renderAlert(pendingAlerts.shift());
    });
    connect();
  }
})();
