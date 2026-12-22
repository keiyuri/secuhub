// 마우스·키보드 입력이 있을 때만 서버에 알린다. 서버는 이 시각으로 자리 비움을 판단해, 오래 비웠던
// 화면에서는 다시 로그인하기 전까지 게이트 명령을 거부한다(UserActivity.kt).
(function () {
  // 서버 기준 시간(분 단위)보다 충분히 짧으면 되고, 입력마다 요청을 보낼 필요는 없다.
  var REPORT_INTERVAL_MS = 30000;
  var INPUT_EVENTS = ['pointerdown', 'pointermove', 'keydown', 'wheel', 'touchstart'];

  function createActivityReporter(send, now, intervalMs) {
    var last = -Infinity;
    return function () {
      var time = now();
      if (time - last < intervalMs) return;
      last = time;
      send();
    };
  }

  function meta(name) {
    var el = document.querySelector('meta[name="' + name + '"]');
    return el ? el.getAttribute('content') : null;
  }

  function init(notice) {
    function show() { notice.classList.remove('d-none'); }
    if (/[?&]idleLogin=1/.test(location.search)) show();
    var report = createActivityReporter(function () {
      var headers = {};
      if (meta('_csrf_header')) headers[meta('_csrf_header')] = meta('_csrf');
      fetch(notice.getAttribute('data-activity-url'), { method: 'POST', headers: headers, credentials: 'same-origin' })
        .then(function (response) { return response.ok ? response.json() : null; })
        .then(function (body) { if (body && body.loginRequired) show(); })
        .catch(function () {});
    }, Date.now, REPORT_INTERVAL_MS);
    INPUT_EVENTS.forEach(function (type) {
      document.addEventListener(type, report, { passive: true, capture: true });
    });
  }

  if (typeof document !== 'undefined') {
    var notice = document.getElementById('idle-login-notice');
    if (notice) init(notice);
  }

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = { createActivityReporter: createActivityReporter };
  }
})();
