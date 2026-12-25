// 대시보드 위치 지도 위젯 — 보고 있는 위치의 그룹 상태만 5초마다 읽는다(위치 배치도 화면과 같은 API).
(function () {
  'use strict';

  var widget = document.getElementById('rt-map-widget');
  if (!widget) return;

  var POLL_INTERVAL_MS = 5000;
  // 응답이 없으면 실패도 오지 않아 이전 색이 계속 남는다. 이 시간이 지나면 끊어 확인 불가로 되돌린다.
  var REQUEST_TIMEOUT_MS = 15000;
  var STORAGE_KEY = 'dashboard-map-location';
  var STATE_CLASS = { fault: 'text-bg-danger', offline: 'text-bg-dark', ok: 'text-bg-success', unknown: 'text-bg-secondary' };
  var select = document.getElementById('rt-map-select');
  var sections = Array.prototype.slice.call(widget.querySelectorAll('.rt-map-location'));
  if (sections.length === 0) return;

  function currentSection() {
    return sections.filter(function (s) { return !s.classList.contains('d-none'); })[0];
  }

  // 색을 구분하지 못해도 읽을 수 있게 기호를 이름 앞에 붙인다.
  function paint(marker, state, symbol, description) {
    Object.keys(STATE_CLASS).forEach(function (key) { marker.classList.toggle(STATE_CLASS[key], key === state); });
    var name = marker.getAttribute('data-grp-name');
    marker.textContent = symbol + ' ' + name;
    marker.title = name + ' — ' + description;
    marker.setAttribute('aria-label', marker.title);
  }

  function apply(section, statuses) {
    var byGroup = {};
    (statuses || []).forEach(function (s) { byGroup[s.grpId] = s; });
    section.querySelectorAll('.rt-map-group').forEach(function (marker) {
      var s = byGroup[marker.getAttribute('data-grp-id')];
      if (!statuses) return paint(marker, 'unknown', '◌', '상태를 읽지 못했습니다');
      if (!s) return paint(marker, 'unknown', '◌', '등록된 장치가 없습니다');
      var counts = '장치 ' + s.total.toLocaleString('en-US') + '대, 미연결 ' + s.offline.toLocaleString('en-US') + '대, 미해결 장애 ' + s.faults.toLocaleString('en-US') + '건';
      if (s.faults > 0) return paint(marker, 'fault', '■', counts);
      if (s.offline > 0) return paint(marker, 'offline', '✕', counts);
      return paint(marker, 'ok', '●', counts);
    });
  }

  // 응답은 보낸 순서대로 오지 않는다. 멈췄다가 뒤늦게 끊긴 옛 요청이 그 뒤에 받은 상태를 덮지 않게 한다.
  var lastSent = 0;
  var lastApplied = 0;

  function applyInOrder(order, section, statuses) {
    if (order < lastApplied) return;
    lastApplied = order;
    apply(section, statuses);
  }

  function refresh() {
    var section = currentSection();
    if (document.hidden || !section) return;
    var order = ++lastSent;
    var controller = new AbortController();
    var timeout = setTimeout(function () { controller.abort(); }, REQUEST_TIMEOUT_MS);
    fetch('/gates/locations/' + section.getAttribute('data-loc-id') + '/map/status',
      { headers: { Accept: 'application/json' }, signal: controller.signal })
      .then(function (res) {
        if (!res.ok) throw new Error('HTTP ' + res.status);
        return res.json();
      })
      .then(function (list) { applyInOrder(order, section, list); })
      // 읽지 못하면 이전 색이 현재 상태로 보이지 않게 확인 불가로 되돌린다.
      .catch(function () { applyInOrder(order, section, null); })
      .finally(function () { clearTimeout(timeout); });
  }

  function show(locId) {
    sections.forEach(function (s) { s.classList.toggle('d-none', s.getAttribute('data-loc-id') !== locId); });
  }

  if (select) {
    var saved = localStorage.getItem(STORAGE_KEY);
    // 저장한 위치가 없어졌거나 볼 권한이 없으면 첫 위치를 보여 준다.
    if (sections.some(function (s) { return s.getAttribute('data-loc-id') === saved; })) select.value = saved;
    show(select.value);
    select.addEventListener('change', function () {
      localStorage.setItem(STORAGE_KEY, select.value);
      show(select.value);
      refresh();
    });
  }

  refresh();
  setInterval(refresh, POLL_INTERVAL_MS);
  document.addEventListener('visibilitychange', refresh);
})();
