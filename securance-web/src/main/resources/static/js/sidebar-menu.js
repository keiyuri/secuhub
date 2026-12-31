// 왼쪽 메뉴는 아이콘만 보이게 두고 상단의 ≡ 단추를 누르면 메뉴 이름까지 펼쳐 본문 위에 띄운다. 본문을 밀지 않아 화면이 다시 배치되지 않는다.
// AdminLTE의 접기 기능은 넓은 화면에서 메뉴를 저절로 펼치므로 쓰지 않는다.
(function () {
  var OPEN = 'menu-drawer-open';
  var sidebar = document.querySelector('.app-sidebar');
  var toggle = document.querySelector('[data-menu-toggle]');
  if (!sidebar || !toggle) return;
  var body = document.body;
  // 항목이 아니라 메뉴 자체로 초점을 옮긴다. 첫 항목에 두면 선택된 것처럼 보인다.
  sidebar.setAttribute('tabindex', '-1');

  function setOpen(open) {
    if (open === body.classList.contains(OPEN)) return;
    // 접는 메뉴 안에 초점이 남으면 키보드 사용자가 위치를 잃는다.
    if (!open && sidebar.contains(document.activeElement)) toggle.focus();
    body.classList.toggle(OPEN, open);
    toggle.setAttribute('aria-expanded', String(open));
    // 가림막은 마우스만 막는다. Tab·Enter로 뒤의 게이트 명령 단추가 눌리지 않게 본문을 잠근다.
    document.querySelectorAll('.app-main, .app-footer').forEach(function (area) {
      area.toggleAttribute('inert', open);
    });
    if (open) sidebar.focus({ preventScroll: true });
  }

  toggle.addEventListener('click', function (event) {
    event.preventDefault();
    setOpen(!body.classList.contains(OPEN));
  });

  // 접힌 상태에서는 하위 메뉴가 보이지 않으므로 묶음 아이콘을 누르면 메뉴를 펼친다.
  // AdminLTE의 treeview보다 먼저 받아야 이미 펼쳐 둔 묶음이 다시 접히는 것을 막을 수 있어 capture 단계에서 처리한다.
  sidebar.addEventListener('click', function (event) {
    var group = event.target.closest('a[href="#"]');
    if (!group || body.classList.contains(OPEN)) return;
    event.preventDefault();
    if (group.parentElement.classList.contains('menu-open')) event.stopPropagation();
    setOpen(true);
  }, true);

  // href="#"인 항목은 하위 메뉴를 펼치는 묶음이라 열어 둔다.
  sidebar.addEventListener('click', function (event) {
    var link = event.target.closest('a[href]');
    if (link && link.getAttribute('href') !== '#') setOpen(false);
  });

  // 화재·장애 알림 팝업이 본문 안에 있다. 잠근 채로 두면 팝업을 누를 수 없으므로 팝업이 뜨면 메뉴를 닫는다.
  document.addEventListener('show.bs.modal', function () { setOpen(false); });

  var backdrop = document.querySelector('.menu-backdrop');
  if (backdrop) backdrop.addEventListener('click', function () { setOpen(false); });
  document.addEventListener('keydown', function (event) {
    if (event.key === 'Escape') setOpen(false);
  });
})();
