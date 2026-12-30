// 왼쪽 메뉴는 기본이 아이콘만이고, 아이콘을 누르면 이름까지 펼친 상태를 화면을 옮겨도 유지한다.
const path = require('path');

const SIDEBAR_PATH = path.resolve(__dirname, '../../main/resources/static/js/sidebar-mini.js');

function load(width = 1280) {
  window.innerWidth = width;
  document.body.className = 'sidebar-mini sidebar-collapse';
  document.body.innerHTML = '<aside class="app-sidebar"><a href="#" class="nav-link"><i></i><p>대시보드</p></a></aside>';
  delete require.cache[require.resolve(SIDEBAR_PATH)];
  require(SIDEBAR_PATH);
}

const collapsed = () => document.body.classList.contains('sidebar-collapse');
const flush = () => new Promise((resolve) => setTimeout(resolve, 0));

beforeEach(() => sessionStorage.clear());

it('처음에는 접힌 채로 둔다', () => {
  load();
  expect(collapsed()).toBe(true);
});

it('아이콘을 누르면 펼치고 다음 화면에서도 펼친다', () => {
  load();
  document.querySelector('.nav-link i').click();
  expect(collapsed()).toBe(false);
  load();
  expect(collapsed()).toBe(false);
});

it('위쪽 단추로 다시 접으면 접힌 상태를 기억한다', async () => {
  load();
  document.querySelector('.nav-link').click();
  document.body.classList.add('sidebar-collapse');
  await flush();
  load();
  expect(collapsed()).toBe(true);
});

it('좁은 화면에서는 저장한 펼침 상태를 적용하지 않는다', () => {
  sessionStorage.setItem('sidebar-expanded', '1');
  load(600);
  expect(collapsed()).toBe(true);
});
