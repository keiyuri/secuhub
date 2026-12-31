// 왼쪽 메뉴는 아이콘만 보이게 두고 상단의 ≡ 단추를 누르면 메뉴 이름까지 펼쳐 본문 위에 띄운다.
const path = require('path');

const SCRIPT_PATH = path.resolve(__dirname, '../../main/resources/static/js/sidebar-menu.js');

function load() {
  document.body.className = '';
  document.body.innerHTML = `
    <a href="#" data-menu-toggle aria-expanded="false">≡</a>
    <aside class="app-sidebar">
      <ul>
        <li class="nav-item" id="group-item"><a href="#" class="nav-link" id="group">게이트 관리</a></li>
      </ul>
      <a href="#reports" class="nav-link" id="item"><p>보고서</p></a>
    </aside>
    <main class="app-main"><button id="command">게이트 열기</button></main>
    <footer class="app-footer"></footer>
    <div class="menu-backdrop"></div>`;
  delete require.cache[require.resolve(SCRIPT_PATH)];
  require(SCRIPT_PATH);
}

const $ = (selector) => document.querySelector(selector);
const opened = () => document.body.classList.contains('menu-drawer-open');
const toggle = () => $('[data-menu-toggle]').click();

beforeEach(load);

it('처음에는 메뉴를 접어 둔다', () => {
  expect(opened()).toBe(false);
});

it('≡ 단추를 누를 때마다 열고 닫으며 상태를 알린다', () => {
  toggle();
  expect(opened()).toBe(true);
  expect($('[data-menu-toggle]').getAttribute('aria-expanded')).toBe('true');
  toggle();
  expect(opened()).toBe(false);
  expect($('[data-menu-toggle]').getAttribute('aria-expanded')).toBe('false');
});

it('바깥을 누르거나 Esc를 누르면 닫는다', () => {
  toggle();
  $('.menu-backdrop').click();
  expect(opened()).toBe(false);
  toggle();
  document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
  expect(opened()).toBe(false);
});

it('하위 메뉴를 펼치는 항목은 열어 두고, 화면으로 가는 항목을 누르면 닫는다', () => {
  toggle();
  $('#group').click();
  expect(opened()).toBe(true);
  $('#item p').click();
  expect(opened()).toBe(false);
});

it('열면 초점을 메뉴로 옮기되 특정 항목을 강조하지 않는다', () => {
  toggle();
  expect(document.activeElement).toBe($('.app-sidebar'));
});

it('닫을 때 메뉴 안에 있던 초점은 ≡ 단추로 옮긴다', () => {
  toggle();
  $('#item').focus();
  $('#item').click();
  expect(document.activeElement).toBe($('[data-menu-toggle]'));
});

// 화재·장애 알림 팝업은 본문 안에 있어, 메뉴가 열린 채로 뜨면 누를 수 없다.
it('알림 팝업이 뜨면 메뉴를 닫고 본문 잠금을 푼다', () => {
  toggle();
  $('#command').dispatchEvent(new Event('show.bs.modal', { bubbles: true }));
  expect(opened()).toBe(false);
  expect($('.app-main').hasAttribute('inert')).toBe(false);
});

it('열려 있는 동안에는 가려진 본문을 키보드로도 조작하지 못하게 한다', () => {
  const inert = () => ['.app-main', '.app-footer'].map((s) => $(s).hasAttribute('inert'));
  toggle();
  expect(inert()).toEqual([true, true]);
  document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
  expect(inert()).toEqual([false, false]);
});

// 접힌 상태에서는 하위 메뉴가 보이지 않으므로 묶음 아이콘을 누르면 메뉴를 펼쳐야 한다.
it('접힌 상태에서 묶음 아이콘을 누르면 메뉴를 펼친다', () => {
  $('#group').click();
  expect(opened()).toBe(true);
});

it('이미 펼쳐 둔 묶음은 접힌 상태에서 눌러도 다시 접지 않는다', () => {
  const treeview = vi.fn();
  $('.app-sidebar ul').addEventListener('click', treeview);
  $('#group-item').classList.add('menu-open');
  $('#group').click();
  expect(opened()).toBe(true);
  expect(treeview).not.toHaveBeenCalled();
  // 펼친 메뉴에서는 평소대로 접을 수 있다.
  $('#group').click();
  expect(treeview).toHaveBeenCalledTimes(1);
});
