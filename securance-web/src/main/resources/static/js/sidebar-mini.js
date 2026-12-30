// 왼쪽 메뉴는 아이콘만 보이는 상태가 기본이다. 아이콘을 누르면 이름까지 펼치고, 화면을 옮겨도 유지한다.
// 좁은 화면은 AdminLTE가 메뉴 전체를 숨기고 여는 방식이라 손대지 않는다.
(function () {
  var KEY = 'sidebar-expanded';
  var COLLAPSED = 'sidebar-collapse';
  var sidebar = document.querySelector('.app-sidebar');
  if (!sidebar) return;
  var body = document.body;
  function wide() { return window.innerWidth >= 992; }

  if (wide() && sessionStorage.getItem(KEY) === '1') body.classList.remove(COLLAPSED);

  sidebar.addEventListener('click', function (event) {
    if (!wide() || !body.classList.contains(COLLAPSED) || !event.target.closest('.nav-link')) return;
    body.classList.remove(COLLAPSED);
    sessionStorage.setItem(KEY, '1');
  });

  // 위쪽 ≡ 단추로 접고 펴는 것도 기억한다.
  new MutationObserver(function () {
    if (wide()) sessionStorage.setItem(KEY, body.classList.contains(COLLAPSED) ? '0' : '1');
  }).observe(body, { attributes: true, attributeFilter: ['class'] });
})();
