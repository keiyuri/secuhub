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
        <span class="rt-alert-ip"></span><span class="rt-alert-desc"></span><span class="rt-alert-date"></span>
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
      data: JSON.stringify({ type: 'ALERT', dtlIp: '10.0.0.1', dtlLaneNo: 1, ...fields }),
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
    expect(fetch.mock.calls[0][1].body).toContain('command=RESET_MOTOR');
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
});
