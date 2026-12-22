import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import camera from '../../main/resources/static/js/camera-view.js';

const { createMjpegParser, reconnectDelay, createPlayer, sendGateCommands } = camera;

function part(body) {
  return new TextEncoder().encode(
    '--ffmpeg\r\nContent-type: image/jpeg\r\nContent-length: ' + body.length + '\r\n\r\n' + body + '\r\n',
  );
}

describe('MJPEG 파서', () => {
  it('조각난 입력에서도 프레임을 순서대로 꺼낸다', () => {
    const frames = [];
    const parser = createMjpegParser((f) => frames.push(new TextDecoder().decode(f)));
    const data = new Uint8Array([...part('abc'), ...part('defgh')]);

    for (let i = 0; i < data.length; i += 7) parser.push(data.slice(i, i + 7));

    expect(frames).toEqual(['abc', 'defgh']);
  });
});

describe('재연결 간격', () => {
  it('1초부터 두 배씩 늘고 15초에서 멈춘다', () => {
    expect([0, 1, 2, 3, 4, 10].map(reconnectDelay)).toEqual([1000, 2000, 4000, 8000, 15000, 15000]);
  });
});

describe('재생기', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => vi.useRealTimers());

  function streamOf(chunks) {
    const queue = [...chunks];
    return {
      ok: true,
      redirected: false,
      body: {
        getReader: () => ({
          // 다 보낸 뒤에는 응답이 멈춘 카메라처럼 끝나지 않는다.
          read: () => (queue.length ? Promise.resolve({ done: false, value: queue.shift() }) : new Promise(() => {})),
        }),
      },
    };
  }

  it('프레임이 끊기면 실시간이 아님을 알리고 다시 연결한다', async () => {
    const states = [];
    const fetch = vi.fn(() => Promise.resolve(streamOf([part('a')])));
    const player = createPlayer({ url: '/s', fetch, onFrame: () => {}, onStatus: (text, live) => states.push([text, live]) });

    player.start();
    await vi.advanceTimersByTimeAsync(0);
    expect(states.at(-1)).toEqual(['재생 중', true]);

    await vi.advanceTimersByTimeAsync(8000);
    expect(states.at(-1)[1]).toBe(false);
    await vi.advanceTimersByTimeAsync(1000);
    expect(fetch).toHaveBeenCalledTimes(2);
    player.stop();
  });

  it('서버가 재생목록을 읽고 ffmpeg를 기다리는 최대 40초 동안은 끊지 않는다', async () => {
    const fetch = vi.fn(() => new Promise(() => {}));
    camera.createPlayer({ url: '/s', fetch, onFrame: vi.fn(), onStatus: vi.fn() }).start();

    await vi.advanceTimersByTimeAsync(41000);

    expect(fetch).toHaveBeenCalledTimes(1);
  });

  it('카메라가 없다는 응답이면 다시 시도하지 않는다', async () => {
    const fetch = vi.fn(() => Promise.resolve({
      ok: false, status: 404, redirected: false,
      headers: { get: () => 'text/plain' }, text: () => Promise.resolve('등록된 카메라가 없습니다.'),
    }));
    const states = [];
    const player = createPlayer({ url: '/s', fetch, onFrame: () => {}, onStatus: (text) => states.push(text) });

    player.start();
    await vi.advanceTimersByTimeAsync(60000);

    expect(fetch).toHaveBeenCalledTimes(1);
    expect(states.at(-1)).toBe('등록된 카메라가 없습니다.');
  });
});

describe('게이트 명령', () => {
  const lanes = [{ name: '1번', dtlIp: '10.0.0.1', laneNo: '1' }, { name: '2번', dtlIp: '10.0.0.1', laneNo: '2' }];
  const ok = { ok: true, body: { result: 'SENT' } };

  it('재인증 비밀번호는 한 번만 묻고 모든 레인에 쓴다', async () => {
    const post = vi.fn((lane, command, password) =>
      Promise.resolve(password ? ok : { ok: false, body: { reauthRequired: true } }));
    const prompt = vi.fn(() => 'secret');

    const result = await sendGateCommands(lanes, 'OPEN', { post, prompt, confirm: () => true });

    expect(result).toEqual({ sent: 2, failures: [] });
    expect(prompt).toHaveBeenCalledTimes(1);
  });

  it('비밀번호가 틀리면 남은 레인에 다시 시도하지 않는다', async () => {
    const post = vi.fn(() => Promise.resolve({ ok: false, body: { reauthRequired: true } }));

    const result = await sendGateCommands(lanes, 'OPEN', { post, prompt: () => 'wrong', confirm: () => true });

    expect(post).toHaveBeenCalledTimes(2);
    expect(result.sent).toBe(0);
    expect(result.failures).toHaveLength(1);
  });

  it('재인증 뒤 다시 보낸 요청이 실패해도 결과를 알리고 다음 레인을 보낸다', async () => {
    const post = vi.fn()
      .mockResolvedValueOnce({ ok: false, body: { reauthRequired: true } })
      .mockRejectedValueOnce(new Error('network'))
      .mockResolvedValue({ ok: true, body: {} });

    const outcome = await camera.sendGateCommands([{ name: 'A' }, { name: 'B' }], 'OPEN', {
      post,
      prompt: () => 'pw',
      confirm: () => true,
    });

    expect(outcome).toEqual({ sent: 1, failures: ['A: 요청에 실패했습니다.'] });
  });

  it('화재 레인은 확인을 거절하면 보내지 않는다', async () => {
    const post = vi.fn((lane) => Promise.resolve(
      lane.laneNo === '1' ? { ok: false, body: { fireConfirmRequired: true, message: '화재' } } : ok));

    const result = await sendGateCommands(lanes, 'CLOSE', { post, prompt: () => null, confirm: () => false });

    expect(result.sent).toBe(1);
    expect(result.failures).toEqual(['1번: 화재']);
    expect(post).toHaveBeenCalledTimes(2);
  });
});

describe('로그인 만료 뒤의 게이트 명령', () => {
  const htmlResponse = (over) => ({
    ok: true,
    redirected: false,
    status: 200,
    headers: { get: () => 'text/html;charset=UTF-8' },
    ...over,
  });

  it('로그인 화면으로 돌려보내진 응답은 만료로 알린다', async () => {
    const response = await camera.readCommandResponse(htmlResponse({ redirected: true }));

    expect(response).toEqual({ ok: false, sessionExpired: true, body: {} });
  });

  it('JSON이 아닌 오류는 상태 코드를 알려 준다', async () => {
    const response = await camera.readCommandResponse(htmlResponse({ ok: false, status: 500 }));

    expect(response).toEqual({ ok: false, body: { message: '응답을 읽지 못했습니다(500).' } });
  });

  const jsonResponse = (status, body) => ({
    ok: status < 300,
    redirected: false,
    status,
    headers: { get: () => 'application/json' },
    json: () => Promise.resolve(body),
  });

  // 재인증 요청도 401로 온다(GateControlReauthInterceptor).
  it('재인증을 요구하는 401은 만료로 보지 않고 비밀번호를 묻는다', async () => {
    const answers = [jsonResponse(401, { result: 'REJECTED', reauthRequired: true }), jsonResponse(200, { result: 'SENT' })];
    const prompt = vi.fn(() => 'pw');

    const outcome = await camera.sendGateCommands([{ name: 'A' }], 'OPEN', {
      post: () => Promise.resolve(answers.shift()).then(camera.readCommandResponse),
      prompt,
      confirm: () => true,
    });

    expect(prompt).toHaveBeenCalledTimes(1);
    expect(outcome).toEqual({ sent: 1, failures: [] });
  });

  // 세션이 사라진 뒤의 POST는 CSRF 검사에 걸려 로그인 화면이 아니라 403 오류 응답이 온다.
  it.each([
    ['오류 화면', htmlResponse({ ok: false, status: 403 })],
    ['오류 JSON', jsonResponse(403, { status: 403, error: 'Forbidden' })],
  ])('%s 403은 만료로 알린다', async (name, res) => {
    const response = await camera.readCommandResponse(res);

    expect(response).toEqual({ ok: false, sessionExpired: true, body: {} });
  });

  it('권한 범위 밖이라는 403은 그 사유를 그대로 알린다', async () => {
    const body = { result: 'REJECTED', message: '권한 범위를 벗어난 게이트입니다.' };

    const response = await camera.readCommandResponse(jsonResponse(403, body));

    expect(response).toEqual({ ok: false, body });
  });

  it('만료되면 남은 게이트에 보내지 않는다', async () => {
    const post = vi.fn().mockResolvedValue({ ok: false, sessionExpired: true, body: {} });

    const outcome = await camera.sendGateCommands([{ name: 'A' }, { name: 'B' }], 'OPEN', {
      post,
      prompt: () => null,
      confirm: () => true,
    });

    expect(post).toHaveBeenCalledTimes(1);
    expect(outcome).toEqual({ sent: 0, failures: ['로그인이 만료됐거나 권한이 없습니다. 새로고침해 다시 로그인하세요.'] });
  });
});

describe('보는 동안 세션 유지', () => {
  it('영상이 나오는 동안 1분마다 한 번만 알린다', () => {
    let time = 0;
    const ping = vi.fn();
    const onFrame = camera.createKeepAlive(ping, () => time);

    // 영상 요청 자체가 세션을 갱신하므로 처음에는 보내지 않는다.
    onFrame();
    time = 59000;
    onFrame();
    expect(ping).not.toHaveBeenCalled();

    time = 60000;
    onFrame();
    onFrame();
    expect(ping).toHaveBeenCalledTimes(1);

    time = 120000;
    onFrame();
    expect(ping).toHaveBeenCalledTimes(2);
  });
});

describe('자리를 비운 화면의 세션 유지 상한', () => {
  it('상한 동안 입력이 없으면 알리지 않고, 입력이 있으면 다시 알린다', () => {
    let time = 0;
    const ping = vi.fn();
    const keepAlive = camera.createKeepAlive(ping, () => time, 120000);

    for (time of [60000, 120000]) keepAlive();
    expect(ping).toHaveBeenCalledTimes(2);

    time = 180000;
    keepAlive();
    expect(ping).toHaveBeenCalledTimes(2);

    keepAlive.touch();
    time = 240000;
    keepAlive();
    expect(ping).toHaveBeenCalledTimes(3);
  });

  it('상한이 0이면 입력이 없어도 계속 알린다', () => {
    let time = 0;
    const ping = vi.fn();
    const keepAlive = camera.createKeepAlive(ping, () => time, 0);

    time = 86400000;
    keepAlive();
    expect(ping).toHaveBeenCalledTimes(1);
  });
});
