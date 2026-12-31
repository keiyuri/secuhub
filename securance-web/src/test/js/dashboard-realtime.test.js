// 장애 알림 팝업의 리셋 버튼 — 리셋 패킷이 장비에서 실제로 동작하므로 확인 없이 나가면 안 된다.
const path = require('path');

const SCRIPT_PATH = path.resolve(__dirname, '../../main/resources/static/js/dashboard-realtime.js');

describe('장애 알림 팝업의 리셋 실행', () => {
  let socketListeners;

  beforeEach(() => {
    socketListeners = {};
    document.body.innerHTML = `
      <div id="rt-alert-modal">
        <div class="modal-header"><h5 class="modal-title"></h5></div>
        <span class="rt-alert-device"></span><span class="rt-alert-ip"></span><span class="rt-alert-desc"></span><span class="rt-alert-date"></span>
        <div class="rt-alert-result"></div>
        <button class="rt-alert-reset"></button>
      </div>`;
    vi.stubGlobal('WebSocket', function () {
      this.addEventListener = (type, listener) => { socketListeners[type] = listener; };
      this.close = () => {};
    });
    vi.stubGlobal('fetch', vi.fn(() => new Promise(() => {})));
    delete require.cache[require.resolve(SCRIPT_PATH)];
    require(SCRIPT_PATH);
    alert({ alertType: 'FAULT', motorFault: true });
  });

  function alert(fields) {
    socketListeners.message({
      data: JSON.stringify({ type: 'ALERT', dtlIp: '*.*.0.1', gateKey: 'k1', dtlLaneNo: 1, ...fields }),
    });
  }

  const resetHidden = () => document.querySelector('.rt-alert-reset').classList.contains('d-none');
  const close = () => document.getElementById('rt-alert-modal').dispatchEvent(new Event('hidden.bs.modal'));

  afterEach(() => vi.unstubAllGlobals());

  test('확인창에서 취소하면 전송하지 않는다', () => {
    vi.stubGlobal('confirm', vi.fn(() => false));
    document.querySelector('.rt-alert-reset').click();
    expect(confirm).toHaveBeenCalledWith(expect.stringContaining('모터 리셋'));
    expect(fetch).not.toHaveBeenCalled();
  });

  test('확인하면 모터 리셋을 전송한다', () => {
    vi.stubGlobal('confirm', vi.fn(() => true));
    document.querySelector('.rt-alert-reset').click();
    expect(fetch.mock.calls[0][1].body).toContain('gateKey=k1&dtlLaneNo=1&command=RESET_MOTOR');
  });

  const flush = () => new Promise((resolve) => setTimeout(resolve, 0));
  const respondWithModeWarning = () => vi.stubGlobal('fetch', vi.fn((url, options) => Promise.resolve(
    options.body.includes('confirmMode=true')
      ? { ok: true, status: 202, json: () => Promise.resolve({ message: '접수' }) }
      : { ok: false, status: 409, json: () => Promise.resolve({ modeConfirmRequired: true, message: '모드 경고' }) },
  )));

  test('마지막 모드를 믿기 어려우면 이유를 보여 주고 확인해야 다시 보낸다', async () => {
    respondWithModeWarning();
    vi.stubGlobal('confirm', vi.fn(() => true));
    document.querySelector('.rt-alert-reset').click();
    await flush();
    expect(confirm).toHaveBeenLastCalledWith(expect.stringContaining('모드 경고'));
    expect(fetch).toHaveBeenCalledTimes(2);
    expect(document.querySelector('.rt-alert-result').textContent).toContain('접수');
  });

  test('모드 확인을 취소하면 다시 보내지 않는다', async () => {
    respondWithModeWarning();
    vi.stubGlobal('confirm', vi.fn((message) => !message.includes('모드 경고')));
    document.querySelector('.rt-alert-reset').click();
    await flush();
    expect(fetch).toHaveBeenCalledTimes(1);
    expect(document.querySelector('.rt-alert-result').textContent).toContain('모드 경고');
  });

  test('어느 장치의 몇 번 레인인지 팝업과 확인창에 보여 준다', () => {
    close();
    alert({ alertType: 'FAULT', motorFault: true, deviceName: '정문 1번', dtlLaneNo: 2, analDate: '202612241030' });
    vi.stubGlobal('confirm', vi.fn(() => false));
    document.querySelector('.rt-alert-reset').click();
    expect(document.querySelector('.rt-alert-device').textContent).toBe('정문 1번 · 레인 2');
    expect(document.querySelector('.rt-alert-date').textContent).toBe('2026-12-24 10:30');
    expect(confirm).toHaveBeenCalledWith(expect.stringContaining('정문 1번 · 레인 2'));
  });

  test('장치명이 없으면 가린 IP와 레인을 보여 준다', () => {
    close();
    alert({ alertType: 'FAULT', motorFault: true, deviceName: '' });
    expect(document.querySelector('.rt-alert-device').textContent).toBe('*.*.0.1 · 레인 1');
  });

  test('모터 장애가 아닌 장애에는 리셋 버튼을 숨긴다', () => {
    close();
    alert({ alertType: 'FAULT', motorFault: false });
    expect(resetHidden()).toBe(true);
  });

  test('화재에는 리셋 버튼을 보인다', () => {
    close();
    alert({ alertType: 'FAULT', motorFault: false });
    close();
    alert({ alertType: 'FIRE', motorFault: false });
    expect(resetHidden()).toBe(false);
  });

  test('같은 레인의 다른 장애 알림이 와도 모터 리셋 버튼은 남는다', () => {
    alert({ alertType: 'FAULT', motorFault: false });
    expect(resetHidden()).toBe(false);
  });

  const title = () => document.querySelector('.modal-title').textContent;
  const device = () => document.querySelector('.rt-alert-device').textContent;
  const result = () => document.querySelector('.rt-alert-result').textContent;

  test('장애 팝업이 열려 있어도 화재를 바로 보여 주고, 닫으면 보던 장애로 돌아간다', () => {
    alert({ alertType: 'FAULT', dtlLaneNo: 3 });
    alert({ alertType: 'FIRE', dtlLaneNo: 2 });
    expect(title()).toBe('화재·비상 경고');
    close();
    expect([title(), device()]).toEqual(['게이트 장애 알림', '*.*.0.1 · 레인 1']);
    close();
    expect(device()).toBe('*.*.0.1 · 레인 3');
  });

  test('열린 화재 팝업은 다른 화재나 장애로 바뀌지 않는다', () => {
    alert({ alertType: 'FIRE', dtlLaneNo: 2 });
    alert({ alertType: 'FIRE', dtlLaneNo: 4 });
    alert({ alertType: 'FAULT', dtlLaneNo: 5 });
    expect(device()).toBe('*.*.0.1 · 레인 2');
    close();
    expect(device()).toBe('*.*.0.1 · 레인 4');
  });

  test('팝업이 닫히는 중에 온 화재는 다 닫힌 뒤에 보여 준다', () => {
    alert({ alertType: 'FAULT', dtlLaneNo: 3 });
    document.getElementById('rt-alert-modal').dispatchEvent(new Event('hide.bs.modal'));
    alert({ alertType: 'FIRE', dtlLaneNo: 2 });
    close();
    expect([title(), device()]).toEqual(['화재·비상 경고', '*.*.0.1 · 레인 2']);
  });

  test('늦게 온 리셋 결과는 다른 팝업에 적지 않고 보낸 팝업에 보여 준다', async () => {
    let respond;
    vi.stubGlobal('fetch', vi.fn(() => new Promise((resolve) => { respond = resolve; })));
    vi.stubGlobal('confirm', vi.fn(() => true));
    document.querySelector('.rt-alert-reset').click();
    alert({ alertType: 'FIRE', dtlLaneNo: 2 });
    respond({ ok: true, status: 202, json: () => Promise.resolve({ message: '접수' }) });
    await flush();
    expect(result()).toBe('');
    close();
    expect(result()).toContain('접수');
    expect(document.querySelector('.rt-alert-reset').disabled).toBe(false);
  });

  test('다른 팝업이 떠 있을 때의 모드 확인창에는 리셋할 장치를 적는다', async () => {
    respondWithModeWarning();
    vi.stubGlobal('confirm', vi.fn(() => true));
    document.querySelector('.rt-alert-reset').click();
    alert({ alertType: 'FIRE', dtlLaneNo: 2 });
    await flush();
    expect(confirm).toHaveBeenLastCalledWith(expect.stringContaining('레인 1\n모드 경고'));
  });
});

describe('최근 오류 표의 실시간 갱신', () => {
  afterEach(() => vi.unstubAllGlobals());

  test('템플릿이 렌더링한 표 본문을 새 목록으로 바꾼다', () => {
    // 템플릿과 스크립트의 id가 어긋나면 표가 조용히 멈추므로 실제 템플릿의 id를 읽어 쓴다.
    const template = require('fs').readFileSync(
      path.resolve(__dirname, '../../main/resources/templates/dashboard.html'), 'utf8');
    const id = template.match(/<tbody id="([^"]+)"/)[1];
    const listeners = {};
    document.body.innerHTML = `<div id="rt-alert-modal"></div><table><tbody id="${id}"></tbody></table>`;
    vi.stubGlobal('WebSocket', function () {
      this.addEventListener = (type, listener) => { listeners[type] = listener; };
    });
    delete require.cache[require.resolve(SCRIPT_PATH)];
    require(SCRIPT_PATH);
    listeners.message({ data: JSON.stringify({
      type: 'SUMMARY', summary: {},
      recentErrors: [{ dtlIp: '10.0.0.1', description: 'FIRE ALARM', analDate: '202612240000', resolveYn: 'N' }],
    }) });
    expect(document.getElementById(id).textContent).toContain('FIRE ALARM');
  });
});

describe('상태 배너와 요약 값', () => {
  let listeners;
  let sockets;

  beforeEach(() => {
    vi.useFakeTimers();
    listeners = {};
    sockets = [];
    document.body.className = '';
    document.body.innerHTML = `
      <div id="rt-banner" class="text-bg-success" data-level="OK">
        <strong id="rt-banner-label">● 정상</strong><span id="rt-banner-detail">이상 없음</span>
        <span id="rt-banner-updated"></span><span id="rt-banner-age"></span></div>
      <span id="rt-people-in"></span><span id="rt-people-remaining"></span>
      <div id="rt-fault-stats"></div><table><tbody id="rt-activities"></tbody></table>
      <span id="rt-clients"></span><span id="rt-host-cpu"></span><span id="rt-host-memory"></span><span id="rt-host-disk"></span><div id="rt-host-disk-gauge" class="rt-gauge"></div><span id="rt-host-disk-level"></span><div id="rt-host-cpu-gauge"></div><span id="rt-host-cpu-level"></span><div id="rt-host-memory-gauge"></div><span id="rt-host-memory-level"></span>
      <svg><path id="rt-host-cpu-arc"></path><path id="rt-host-memory-arc"></path><path id="rt-host-disk-arc"></path></svg>
      <ul id="rt-problems"></ul><div id="rt-ticker"></div>
      <div id="rt-alert-modal"></div>`;
    vi.stubGlobal('WebSocket', function () {
      this.addEventListener = (type, listener) => { listeners[type] = listener; };
      this.close = vi.fn(() => listeners.close());
      sockets.push(this);
    });
    delete require.cache[require.resolve(SCRIPT_PATH)];
    require(SCRIPT_PATH);
  });

  afterEach(() => {
    vi.clearAllTimers();
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  const text = (id) => document.getElementById(id).textContent;
  const push = (fields) => listeners.message({ data: JSON.stringify({ type: 'SUMMARY', summary: {}, ...fields }) });
  const crit = { level: 'CRIT', label: '■ 장애', detail: '미해결 장애 2건' };

  test('30초 넘게 받지 못하면 정상이던 배너를 확인 불가로 바꾼다', () => {
    vi.advanceTimersByTime(30000);
    expect(text('rt-banner-label')).toBe('● 정상');
    vi.advanceTimersByTime(1000);
    expect(text('rt-banner-label')).toBe('◌ 확인 불가');
    expect(document.getElementById('rt-banner').className).toBe('text-bg-secondary');
    expect(document.body.classList.contains('rt-stale')).toBe(true);
  });

  test('마지막 값이 장애였으면 받지 못해도 장애를 유지하고 마지막 값이라고 알린다', () => {
    push({ banner: crit });
    vi.advanceTimersByTime(31000);
    expect(text('rt-banner-label')).toBe('■ 장애');
    expect(text('rt-banner-detail')).toBe('마지막 수신 값: 미해결 장애 2건');
  });

  test('다시 받으면 배너와 흐림 표시를 되돌린다', () => {
    vi.advanceTimersByTime(31000);
    push({ banner: { level: 'WARN', label: '▲ 주의', detail: '미연결 1대' } });
    expect(text('rt-banner-label')).toBe('▲ 주의');
    expect(document.body.classList.contains('rt-stale')).toBe(false);
    expect(text('rt-banner-updated')).toMatch(/^\d{2}:\d{2}:\d{2}$/);
    expect(text('rt-banner-age')).toBe('(0초 전)');
  });

  // 랜선이 빠지면 브라우저는 close를 받지 못해, 직접 끊지 않으면 새로 고칠 때까지 멈춰 있다.
  test('끊겼다는 신호 없이 수신이 멈추면 연결을 새로 맺는다', () => {
    vi.advanceTimersByTime(30000);
    expect(sockets[0].close).not.toHaveBeenCalled();
    vi.advanceTimersByTime(4000);
    expect(sockets[0].close).toHaveBeenCalledTimes(1);
    expect(sockets).toHaveLength(2);
    // 새 연결에도 같은 시간을 준다.
    vi.advanceTimersByTime(25000);
    expect(sockets[1].close).not.toHaveBeenCalled();
  });

  test('같은 목록을 다시 받으면 표를 새로 그리지 않는다', () => {
    const activities = [{ dtlIp: '10.0.0.1', dtlLaneNo: 1, deviceName: '정문', occurredAt: 't', fault: true, typeName: '화재 경보' }];
    push({ activities });
    const row = document.getElementById('rt-activities').rows[0];
    push({ activities });
    expect(document.getElementById('rt-activities').rows[0]).toBe(row);
  });

  test('읽지 못한 값은 0이 아니라 줄표와 안내로 보여 준다', () => {
    push({ summary: { people: null }, faultStats: null });
    expect(text('rt-people-in')).toBe('—');
    expect(text('rt-fault-stats')).toContain('읽지 못했습니다');
    push({ summary: { people: { inCount: 0, outCount: 0, remaining: 0 } }, faultStats: [] });
    expect(text('rt-people-in')).toBe('0');
  });

  test('건수는 처음 그린 화면과 같이 천 단위 쉼표를 넣는다', () => {
    push({
      summary: { people: { inCount: 1234567, outCount: 0, remaining: 1000 } },
      faultStats: [{ name: '화재 경보', total: 12345, resolved: 1000, unresolved: 11345 }],
    });
    expect(text('rt-people-in')).toBe('1,234,567');
    expect(text('rt-people-remaining')).toBe('1,000');
    const tile = document.getElementById('rt-fault-stats').children[0];
    expect([...tile.children].map((c) => c.textContent)).toEqual(['화재 경보', '12,345', '미해결 11,345']);
  });

  test('접속 클라이언트·서버 PC·서버 문제를 갱신하고 문제는 알림 띠에도 흘린다', () => {
    push({ system: { clients: 3, maxClients: 5, host: { cpu: 12, memory: null, disk: 95 }, problems: ['<b>디스크</b>'] } });
    expect(text('rt-clients')).toBe('3 / 5');
    expect(text('rt-host-cpu')).toBe('12%');
    expect(text('rt-host-memory')).toBe('—');
    // 게이지 호는 pathLength=100이라 사용률이 곧 채우는 길이다. 값이 없으면 비운다.
    const arc = (name) => document.getElementById('rt-host-' + name + '-arc').getAttribute('stroke-dasharray');
    expect([arc('cpu'), arc('memory'), arc('disk')]).toEqual(['12 100', '0 100', '95 100']);

    expect(text('rt-problems')).toBe('▲ <b>디스크</b>');
    expect(text('rt-ticker')).toBe('▲ <b>디스크</b>');
    const gauge = document.getElementById('rt-host-disk-gauge');
    [['caution', '주의'], ['warning', '경고'], [null, '']].forEach(([level, label]) => {
      push({ system: { clients: 3, maxClients: 5, host: { cpu: 12, memory: null, disk: 30 }, diskLevel: level, problems: [] } });
      expect(gauge.className).toBe(level ? 'rt-gauge rt-level-' + level : 'rt-gauge');
      expect(text('rt-host-disk-level')).toBe(label);
    });
    push({ system: { clients: 3, maxClients: 5, host: { cpu: 65, memory: 85, disk: 30 }, cpuLevel: 'caution', memoryLevel: 'warning', problems: [] } });
    expect([document.getElementById('rt-host-cpu-gauge').className, text('rt-host-cpu-level')]).toEqual(['rt-gauge rt-level-caution', '주의']);
    expect([document.getElementById('rt-host-memory-gauge').className, text('rt-host-memory-level')]).toEqual(['rt-gauge rt-level-warning', '경고']);
  });

  test('목록의 DB 값은 이스케이프하고 장치명이 없으면 가린 IP를 쓴다', () => {
    push({ activities: [
      { dtlIp: '10.0.0.1', dtlLaneNo: 1, deviceName: '<img src=x>', occurredAt: 't', fault: true, typeName: '화재 경보', resolved: false },
      { dtlIp: '*.*.0.2', dtlLaneNo: 2, deviceName: '', occurredAt: 't', fault: false, typeName: '뒤따름', resolved: false },
    ] });
    const body = document.getElementById('rt-activities');
    expect(body.querySelector('img')).toBeNull();
    const rows = [...body.rows].map((row) => [...row.cells].map((c) => c.textContent));
    expect(rows[0][2]).toBe('장애 화재 경보 미해결');
    expect(rows[1]).toEqual(['t', '*.*.0.2 · 레인 2', '이벤트 뒤따름']);
  });
});

describe('장애·이벤트 목록은 5건 높이만 보이고 나머지는 스크롤한다', () => {
  let listeners;

  beforeEach(() => {
    listeners = {};
    document.body.innerHTML = `
      <div id="rt-alert-modal"></div>
      <div class="rt-five"><table><thead><tr><th></th></tr></thead><tbody id="rt-recent-errors"></tbody></table></div>
      <div class="rt-five"><table><thead><tr><th></th></tr></thead><tbody id="rt-activities"></tbody></table></div>`;
    // jsdom은 배치를 계산하지 않아, 머리글 30px·행 20px인 표를 흉내 낸다.
    vi.spyOn(HTMLElement.prototype, 'offsetTop', 'get').mockImplementation(function () { return 30 + this.sectionRowIndex * 20; });
    vi.spyOn(HTMLElement.prototype, 'offsetHeight', 'get').mockImplementation(function () { return this.tagName === 'TR' ? 20 : 0; });
    vi.stubGlobal('WebSocket', function () {
      this.addEventListener = (type, listener) => { listeners[type] = listener; };
    });
    delete require.cache[require.resolve(SCRIPT_PATH)];
    require(SCRIPT_PATH);
  });

  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  const rows = (count) => Array.from({ length: count }, (_, i) => ({ dtlIp: '*.*.0.1', dtlLaneNo: i }));
  const push = (fields) => listeners.message({ data: JSON.stringify({ type: 'SUMMARY', summary: {}, ...fields }) });
  const height = (id) => document.getElementById(id).closest('.rt-five').style.getPropertyValue('--rt-five-height');

  test('6건 이상이면 다섯 번째 행까지의 높이로 제한한다', () => {
    push({ recentErrors: rows(8), activities: rows(50) });
    expect(height('rt-recent-errors')).toBe('130px');
    expect(height('rt-activities')).toBe('130px');
  });

  test('5건 이하로 줄면 높이 제한을 푼다', () => {
    push({ recentErrors: rows(6) });
    push({ recentErrors: rows(5) });
    expect(height('rt-recent-errors')).toBe('');
  });

  test('서버가 처음 그린 목록에도 적용한다', () => {
    document.getElementById('rt-activities').innerHTML = '<tr></tr>'.repeat(6);
    window.dispatchEvent(new Event('resize'));
    expect(height('rt-activities')).toBe('130px');
  });
});
