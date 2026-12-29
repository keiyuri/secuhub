// 대시보드 지도 위젯 — 상태를 모를 때 이전 색이 현재 상태로 보이면 안 된다.
const path = require('path');

const SCRIPT_PATH = path.resolve(__dirname, '../../main/resources/static/js/dashboard-map.js');

describe('대시보드 위치 지도', () => {
  let response;

  beforeEach(() => {
    vi.useFakeTimers();
    const store = {};
    vi.stubGlobal('localStorage', {
      getItem: (key) => (key in store ? store[key] : null),
      setItem: (key, value) => { store[key] = String(value); },
    });
    document.body.innerHTML = `
      <div id="rt-map-widget">
        <select id="rt-map-select"><option value="1">본관</option><option value="2">별관</option></select>
        <section class="rt-map-location" data-loc-id="1">
          <a class="rt-map-group text-bg-secondary" data-grp-id="11" data-grp-name="정문"></a>
          <a class="rt-map-group text-bg-secondary" data-grp-id="12" data-grp-name="후문"></a>
          <a class="rt-map-group text-bg-secondary" data-grp-id="13" data-grp-name="옥상"></a>
          <a class="rt-map-group text-bg-secondary" data-grp-id="14" data-grp-name="빈 그룹"></a>
        </section>
        <section class="rt-map-location d-none" data-loc-id="2"></section>
      </div>`;
    response = () => Promise.resolve({ ok: true, json: () => Promise.resolve([
      { grpId: 11, total: 2, offline: 1, faults: 1234 },
      { grpId: 12, total: 2, offline: 1, faults: 0 },
      { grpId: 13, total: 2, offline: 0, faults: 0 },
    ]) });
    vi.stubGlobal('fetch', vi.fn(() => response()));
  });

  afterEach(() => {
    vi.clearAllTimers();
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  const load = async () => {
    delete require.cache[require.resolve(SCRIPT_PATH)];
    require(SCRIPT_PATH);
    await vi.advanceTimersByTimeAsync(0);
  };
  const labels = () => [...document.querySelectorAll('.rt-map-group')].map((m) => m.textContent);

  test('배치도 이미지의 가로세로 비를 틀에 알려 카드 크기에 맞춰 키울 수 있게 한다', async () => {
    document.querySelector('[data-loc-id="1"]').insertAdjacentHTML('afterbegin', '<div class="rt-map"><img></div>');
    const img = document.querySelector('.rt-map img');
    Object.defineProperty(img, 'naturalWidth', { value: 800 });
    Object.defineProperty(img, 'naturalHeight', { value: 400 });
    await load();
    img.dispatchEvent(new Event('load'));
    const frame = document.querySelector('.rt-map');
    expect(frame.style.getPropertyValue('--rt-map-ar')).toBe('2');
    expect(frame.classList.contains('rt-map-sized')).toBe(true);
  });

  test('틀 밖으로 나가 잘릴 표시는 안쪽으로 밀어 넣는다', async () => {
    const section = document.querySelector('[data-loc-id="1"]');
    const marker = section.querySelector('[data-grp-id="11"]');
    section.insertAdjacentHTML('afterbegin', '<div class="rt-map"></div>');
    const frame = section.querySelector('.rt-map');
    frame.appendChild(marker);
    frame.getBoundingClientRect = () => ({ left: 100, right: 300, top: 0, bottom: 100 });
    marker.getBoundingClientRect = () => ({ left: 60, right: 140, top: 91, bottom: 109 });
    await load();
    expect(marker.style.marginLeft).toBe('40px');
    expect(marker.style.marginTop).toBe('-9px');
  });

  test('장애, 미연결, 정상 순으로 판정하고 장치가 없는 그룹은 정상으로 보이지 않는다', async () => {
    await load();
    expect(labels()).toEqual(['■ 정문', '✕ 후문', '● 옥상', '◌ 빈 그룹']);
    expect(document.querySelector('[data-grp-id="11"]').title).toContain('미해결 장애 1,234건');
  });

  test('화재·비상 경보는 장애보다 먼저 표시하고 장애만 보기 링크를 쓰지 않는다', async () => {
    const marker = document.querySelector('[data-grp-id="11"]');
    marker.setAttribute('href', '/reports/events?grpId=11&faultOnly=true');
    response = () => Promise.resolve({ ok: true, json: () => Promise.resolve([
      { grpId: 11, total: 2, offline: 1, faults: 3, alarms: 1 },
    ]) });
    await load();
    expect(marker.textContent).toBe('▲ 정문');
    expect(marker.classList.contains('text-bg-warning')).toBe(true);
    expect(marker.getAttribute('href')).toBe('/reports/events?grpId=11&faultOnly=false');
  });

  test('응답이 오지 않으면 끊고 확인 불가로 되돌린다', async () => {
    await load();
    fetch.mockImplementation((url, options) => new Promise((resolve, reject) => {
      options.signal.addEventListener('abort', () => reject(new Error('abort')));
    }));
    await vi.advanceTimersByTimeAsync(5000);
    expect(labels()[2]).toBe('● 옥상');
    await vi.advanceTimersByTimeAsync(15000);
    expect(labels().every((label) => label.startsWith('◌'))).toBe(true);
  });

  test('멈춘 옛 요청이 끊겨도 그 뒤에 받은 상태를 덮지 않는다', async () => {
    await load();
    fetch.mockImplementationOnce((url, options) => new Promise((resolve, reject) => {
      options.signal.addEventListener('abort', () => reject(new Error('abort')));
    }));
    await vi.advanceTimersByTimeAsync(5000);
    // 다음 두 주기는 정상으로 받고, 그 뒤 주기의 응답이 오기 전에 옛 요청이 끊긴다.
    await vi.advanceTimersByTimeAsync(10000);
    fetch.mockImplementation(() => new Promise(() => {}));
    await vi.advanceTimersByTimeAsync(5000);
    expect(labels()[2]).toBe('● 옥상');
  });

  test('상태를 읽지 못하면 확인 불가로 되돌린다', async () => {
    await load();
    response = () => Promise.resolve({ ok: false, status: 500 });
    await vi.advanceTimersByTimeAsync(5000);
    expect(labels().every((label) => label.startsWith('◌'))).toBe(true);
    expect(document.querySelector('[data-grp-id="13"]').classList.contains('text-bg-success')).toBe(false);
  });

  test('고른 위치를 기억하고 그 위치만 조회한다', async () => {
    await load();
    const select = document.getElementById('rt-map-select');
    select.value = '2';
    select.dispatchEvent(new Event('change'));
    expect(fetch).toHaveBeenLastCalledWith('/gates/locations/2/map/status', expect.anything());
    expect(document.querySelector('[data-loc-id="1"]').classList.contains('d-none')).toBe(true);
    expect(localStorage.getItem('dashboard-map-location')).toBe('2');
  });

  test('저장한 위치가 없어졌으면 첫 위치를 보여 준다', async () => {
    localStorage.setItem('dashboard-map-location', '99');
    await load();
    expect(document.querySelector('[data-loc-id="1"]').classList.contains('d-none')).toBe(false);
  });
});
