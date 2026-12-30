// 위치 배치도 — 끌기가 취소되거나 누르기만 했을 때 저장된 그룹 위치가 바뀌면 안 된다.
const fs = require('fs');
const path = require('path');

const TEMPLATE_PATH = path.resolve(__dirname, '../../main/resources/templates/gates/location-map.html');

// 스크립트가 템플릿 안에 있으므로 꺼내서 Thymeleaf 값만 채워 실행한다.
const script = () => {
  const source = fs.readFileSync(TEMPLATE_PATH, 'utf8').match(/<script[^>]*th:inline="javascript"[^>]*>([\s\S]*?)<\/script>/)[1];
  return source
    .replace(/\/\*\[\[\$\{location\.locMapWidth}]]\*\/ 0/, '1000')
    .replace(/\/\*\[\[\$\{location\.locMapHeight}]]\*\/ 0/, '500')
    .replace(/\/\*\[\[\$\{location\.locId}]]\*\/ 0/, '1');
};

describe('위치 배치도 끌기', () => {
  let marker;

  beforeEach(() => {
    vi.useFakeTimers();
    vi.stubGlobal('fetch', vi.fn(() => Promise.resolve({ ok: true, json: () => Promise.resolve([]) })));
    document.body.innerHTML = `
      <div id="mapContainer"><div class="group-marker" data-grp-id="7" data-grp-name="정문" style="left:40%;top:60%;"></div></div>`;
    marker = document.querySelector('.group-marker');
    marker.setPointerCapture = () => {};
    document.getElementById('mapContainer').getBoundingClientRect = () => ({ left: 0, top: 0, width: 1000, height: 500 });
    new Function(script())();
  });

  afterEach(() => {
    vi.clearAllTimers();
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  const fire = (type, x, y) => marker.dispatchEvent(new MouseEvent(type, { bubbles: true, clientX: x, clientY: y }));
  const saved = () => fetch.mock.calls.filter(([url]) => url.endsWith('/position')).map(([, options]) => options.body);
  const position = () => [marker.style.left, marker.style.top];

  test('끌어 놓으면 놓은 자리를 저장한다', () => {
    fire('pointerdown', 400, 300);
    fire('pointermove', 500, 250);
    fire('pointerup', 500, 250);

    expect(saved()).toEqual(['x=500&y=250']);
    expect(position()).toEqual(['50%', '50%']);
  });

  test('취소된 끌기는 저장하지 않고 원래 자리로 돌린다', () => {
    fire('pointerdown', 400, 300);
    fire('pointermove', 500, 250);
    // 취소 이벤트의 좌표는 0일 수 있다. 저장하면 (0,0), 곧 미배치가 된다.
    fire('pointercancel', 0, 0);

    expect(saved()).toEqual([]);
    expect(position()).toEqual(['40%', '60%']);
  });

  test('저장하지 못하면 원래 자리로 돌린다', async () => {
    vi.stubGlobal('alert', vi.fn());
    fetch.mockImplementation(() => Promise.resolve({ ok: false, status: 500 }));
    fire('pointerdown', 400, 300);
    fire('pointermove', 500, 250);
    fire('pointerup', 500, 250);
    await vi.advanceTimersByTimeAsync(0);

    expect(alert).toHaveBeenCalled();
    expect(position()).toEqual(['40%', '60%']);
  });

  test('왼쪽 위 끝에 놓아도 미배치 좌표 (0,0)으로 저장하지 않는다', () => {
    fire('pointerdown', 400, 300);
    fire('pointermove', 0, 0);
    fire('pointerup', 0, 0);

    expect(saved()).toEqual(['x=1&y=1']);
  });

  test('누르기만 하면 저장하지 않는다', () => {
    fire('pointerdown', 405, 305);
    fire('pointerup', 405, 305);

    expect(saved()).toEqual([]);
    expect(position()).toEqual(['40%', '60%']);
  });
});

test('마커는 터치로 끌 때 화면이 대신 스크롤되지 않게 한다', () => {
  const html = fs.readFileSync(TEMPLATE_PATH, 'utf8');
  expect(html).toMatch(/cursor:grab;[^"]*touch-action:none/);
});
