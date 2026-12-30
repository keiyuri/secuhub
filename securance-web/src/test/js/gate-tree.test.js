// gate-tree.js 회귀 테스트(2026-08-20 Opus 전체 리뷰 지적 — "가장 자주 깨지는 코드가 가장
// 검증이 없다": 최근 커밋 15건 중 8건이 이 파일의 버그 수정이었는데 테스트가 하나도 없었다).
//
// 프로덕션 파일(static/js/gate-tree.js) 자체는 <script> 태그로 로드되는 순정 IIFE라 모듈
// 시스템이 없다 — 파일 맨 아래의 테스트 전용 훅(`typeof module !== 'undefined'`로 가드)이
// CommonJS 환경(Vitest/Node)에서만 내부 함수를 module.exports로 노출한다. 그 가드 덕분에
// 브라우저 동작은 전혀 바뀌지 않는다.
// describe/test/expect/vi/beforeEach은 vitest.config.js의 `test.globals: true`가 전역으로
// 주입한다 — 이 파일이 CommonJS라 `require('vitest')`를 쓸 수 없다(Vitest가 명시적으로 금지).
const path = require('path');

const GATE_TREE_PATH = path.resolve(
  __dirname,
  '../../main/resources/static/js/gate-tree.js',
);

const realDocument = global.document;

// 아래 테스트들은 document·window를 최소 mock으로 바꿔 끼운다. 새 jsdom 환경에서는 둘 다 getter 전용이라
// 대입할 수 있게 다시 정의한다.
for (const name of ['document', 'window']) {
  Object.defineProperty(global, name, { value: global[name], writable: true, configurable: true });
}

/** require 캐시를 비워 매 테스트마다 IIFE를 새로 실행한다(모듈 내부 상태 격리). */
function loadGateTree() {
  delete require.cache[require.resolve(GATE_TREE_PATH)];
  return require(GATE_TREE_PATH);
}

describe('escapeHtml', () => {
  test('& < > " 를 HTML 엔티티로 이스케이프한다', () => {
    const { escapeHtml } = loadGateTree();
    expect(escapeHtml('<script>alert("x")</script>&')).toBe(
      '&lt;script&gt;alert(&quot;x&quot;)&lt;/script&gt;&amp;',
    );
  });

  test('null/undefined는 빈 문자열로 처리한다', () => {
    const { escapeHtml } = loadGateTree();
    expect(escapeHtml(null)).toBe('');
    expect(escapeHtml(undefined)).toBe('');
  });
});

describe('renderDetail/renderGroup/renderLocation', () => {
  test('레인 이름이 없으면 서버가 가린 dtlIp를 라벨로 쓰고, 게이트 이름은 이스케이프한다', () => {
    const { renderDetail } = loadGateTree();
    // 코드 리뷰 지적(2026-08-28): 게이트 타입은 이제 그룹이 아니라 레인(dtl) 자신의 값이다
    // (GateGroup.gateTypeCode 삭제) — data-gate-type은 d.dtlType에서 나와야 한다.
    const html = renderDetail(
      {},
      {},
      { dtlId: 1, dtlIp: '192.168.0.1', dtlLaneNo: 1, dtlName: '<b>1번</b>', dtlType: 1, online: true },
    );
    expect(html).toContain('&lt;b&gt;1번&lt;/b&gt;');
    expect(html).toContain('data-online="true"');
    expect(html).toContain('data-gate-type="1"');
    expect(html).toContain('text-success'); // online=true → 초록 상태 아이콘
  });

  test('제어 대상은 게이트 키로 담고 IP는 서버가 가린 값을 그대로 보여 준다', () => {
    const { renderDetail } = loadGateTree();
    const html = renderDetail(
      {},
      { gateTypeCode: 1 },
      { dtlId: 1, dtlIp: '*.*.0.1', gateKey: 'k1', dtlLaneNo: 1, online: true },
    );
    expect(html).toContain('data-gate-key="k1"');
    expect(html).toContain('(*.*.0.1 / 레인 1)');
  });

  test('IP·레인은 좁은 트리 칸에서 접히지 않도록 별도 줄 요소로 그린다', () => {
    const { renderDetail } = loadGateTree();
    const html = renderDetail(
      { locId: 1 },
      { grpId: 2 },
      { dtlId: 3, dtlIp: '*.*.0.1', dtlName: '정문 1', dtlLaneNo: 1, online: true, dtlType: 1 }
    );
    expect(html).toContain('<span class="text-muted small gt-dtl-addr">(*.*.0.1 / 레인 1)</span>');
  });

  test('오프라인 레인은 빨간 상태 아이콘을 쓴다', () => {
    const { renderDetail } = loadGateTree();
    const html = renderDetail({}, {}, { dtlId: 2, dtlIp: '192.168.0.2', dtlLaneNo: 1, dtlType: 1, online: false });
    expect(html).toContain('text-danger');
  });

  test('그룹에 레인이 없으면 안내 문구를 표시한다', () => {
    const { renderGroup } = loadGateTree();
    const html = renderGroup({}, { grpId: 1, grpName: '1층', details: [] });
    expect(html).toContain('등록된 레인이 없습니다');
  });

  const lane = (online) => ({ dtlId: 1, dtlIp: '*.*.0.1', dtlLaneNo: 1, dtlType: 1, online });

  test.each([
    ['장애가 있으면 미연결보다 먼저', 2, [true, false], '■', 'text-danger'],
    ['장애 없이 미연결이 있으면', 0, [true, false], '✕', 'text-body'],
    ['모두 연결되면', 0, [true, true], '●', 'text-success'],
    ['장애를 읽지 못하면 정상으로 보이지 않게', null, [true, true], '◌', 'text-secondary'],
    ['레인이 없으면', 0, [], '◌', 'text-secondary'],
  ])('그룹 상태 기호: %s', (_, faults, online, symbol, color) => {
    const { renderGroup } = loadGateTree();
    const html = renderGroup({}, { grpId: 1, grpName: '1층', faults, details: online.map(lane) });
    expect(html).toMatch(new RegExp(`class="gt-state ${color}"[^>]*>${symbol}<`));
  });

  test('상태 기호는 화면 낭독기가 뜻을 읽는다', () => {
    const { renderGroup } = loadGateTree();
    const html = renderGroup({}, { grpId: 1, grpName: '1층', faults: 2, details: [lane(true)] });
    expect(html).toContain('role="img" aria-label="미해결 장애 있음"');
  });

  test('접힌 그룹과 위치에도 미해결 장애 건수를 보인다', () => {
    const { renderLocation } = loadGateTree();
    const html = renderLocation({ locId: 1, locName: '본관', groups: [
      { grpId: 1, grpName: 'A', faults: 1200, details: [lane(true)] },
      { grpId: 2, grpName: 'B', faults: 3, details: [lane(false)] },
    ] });
    expect(html).toContain('장애 1,200');
    expect(html).toContain('장애 3<');
    expect(html).toContain('장애 1,203');
    expect(html).toContain('(1/2 온라인)');
  });

  test('장애가 없으면 장애 배지를 그리지 않는다', () => {
    const { renderLocation } = loadGateTree();
    const html = renderLocation({ locId: 1, locName: '본관', groups: [{ grpId: 1, grpName: 'A', faults: 0, details: [lane(true)] }] });
    expect(html).not.toContain('gt-fault');
  });

  test('빈 트리는 안내 문구만 렌더링한다', () => {
    const { render } = loadGateTree();
    const container = { innerHTML: '', querySelectorAll: () => [] };
    render(container, []);
    expect(container.innerHTML).toContain('등록된 게이트 위치가 없습니다');
  });
});

describe('sendBulkSequentialByIp', () => {
  // 회귀 방지(2026-08-19 사용자 요청) — 같은 dtlIp(물리 컨트롤러)로 가는 요청은 순차 전송하고,
  // 서로 다른 dtlIp끼리는 서로를 기다리지 않아야 한다(GateCtrlDataSet과 동일 이유: 단일 제어
  // 세션만 처리하는 장비에 동시에 여러 TCP 연결이 몰리는 것을 방지).
  test('같은 IP의 요청들은 순서대로 실행되고, 다른 IP는 서로 기다리지 않는다', async () => {
    const { sendBulkSequentialByIp } = loadGateTree();
    const order = [];
    const releasers = {};

    function sendFn(dtlIp, dtlLaneNo) {
      order.push(dtlIp + ':' + dtlLaneNo + ':start');
      return new Promise((resolve) => {
        releasers[dtlIp + ':' + dtlLaneNo] = () => {
          order.push(dtlIp + ':' + dtlLaneNo + ':end');
          resolve({ ok: true });
        };
      });
    }

    const targets = [
      { dtlIp: '10.0.0.1', gateKey: '10.0.0.1', dtlLaneNo: 1 },
      { dtlIp: '10.0.0.1', gateKey: '10.0.0.1', dtlLaneNo: 2 }, // 같은 IP — 레인1이 끝나야 시작
      { dtlIp: '10.0.0.2', gateKey: '10.0.0.2', dtlLaneNo: 1 }, // 다른 IP — 즉시 시작
    ];

    sendBulkSequentialByIp(targets, sendFn);
    await Promise.resolve(); // 마이크로태스크 큐를 한 번 흘려보낸다.

    // 같은 IP의 두 번째 레인은 아직 시작하지 않아야 한다.
    expect(order).toEqual(['10.0.0.1:1:start', '10.0.0.2:1:start']);

    releasers['10.0.0.1:1']();
    // sendFn의 resolve → .then(sendFn) → chains[ip]=.then() 체인을 여러 홉 거치므로, 매크로태스크
    // 경계(setTimeout)로 마이크로태스크 큐 전체를 흘려보낸다.
    await new Promise((r) => setTimeout(r, 0));

    expect(order).toContain('10.0.0.1:2:start');
    releasers['10.0.0.1:2']();
    releasers['10.0.0.2:1']();
  });
});

describe('sendBulkOperationCommand', () => {
  beforeEach(() => {
    global.window = global.window || {};
  });

  // 회귀 방지(2026-08-19/20, 가장 최근 커밋 c581b0e) — 이전에는 첫 대상 요청이 reject(네트워크
  // 오류 등)되면 함수 전체가 reject되어, 재인증이 필요 없는 나머지 대상은 통째로 전송조차 되지
  // 않았다. 상시 개방/폐쇄 같은 위험 명령이 부분 적용된 채로 멈추는 사고로 이어질 수 있었다.
  test('첫 대상 요청이 실패해도 나머지 대상에는 여전히 전송을 시도한다', async () => {
    const gateTree = loadGateTree();
    const attempted = [];
    gateTree.__setPostGateControl((path, dtlIp, dtlLaneNo) => {
      attempted.push(dtlIp);
      if (dtlIp === '10.0.0.1') return Promise.reject(new Error('network down'));
      return Promise.resolve({ ok: true, status: 200, body: { message: 'ok' } });
    });

    const targets = [
      { dtlIp: '10.0.0.1', gateKey: '10.0.0.1', dtlLaneNo: 1 },
      { dtlIp: '10.0.0.2', gateKey: '10.0.0.2', dtlLaneNo: 1 },
      { dtlIp: '10.0.0.3', gateKey: '10.0.0.3', dtlLaneNo: 1 },
    ];

    const promises = await gateTree.sendBulkOperationCommand(targets, 'OPEN');

    expect(promises).not.toBeNull();
    expect(promises).toHaveLength(3);
    // 첫 대상이 reject여도 나머지 두 대상은 실제로 전송을 시도해야 한다(핵심 회귀 지점).
    expect(attempted).toContain('10.0.0.2');
    expect(attempted).toContain('10.0.0.3');
    await expect(promises[0]).rejects.toThrow('network down');
    await expect(promises[1]).resolves.toEqual({ ok: true, status: 200, body: { message: 'ok' } });
  });

  test('재인증이 필요하면 프롬프트를 한 번만 띄우고, 취소하면 아무 대상에도 전송하지 않는다', async () => {
    const gateTree = loadGateTree();
    const attempted = [];
    gateTree.__setPostGateControl((path, dtlIp, dtlLaneNo, command, reauthPassword) => {
      attempted.push({ dtlIp, reauthPassword });
      if (!reauthPassword) return Promise.resolve({ ok: false, status: 401, body: { reauthRequired: true } });
      return Promise.resolve({ ok: true, status: 200, body: { message: 'ok' } });
    });
    global.window.prompt = vi.fn(() => null); // 사용자가 취소.

    const targets = [
      { dtlIp: '10.0.0.1', gateKey: '10.0.0.1', dtlLaneNo: 1 },
      { dtlIp: '10.0.0.2', gateKey: '10.0.0.2', dtlLaneNo: 1 },
    ];

    const result = await gateTree.sendBulkOperationCommand(targets, 'CLOSE');

    expect(result).toBeNull(); // 부분 실행 없이 전체 중단.
    expect(global.window.prompt).toHaveBeenCalledTimes(1);
    // 재인증 여부를 확인하는 첫 호출 1건만 나가고, 취소 후에는 추가 전송이 없어야 한다.
    expect(attempted).toHaveLength(1);
    expect(attempted[0].dtlIp).toBe('10.0.0.1');
  });

  // 틀린 비밀번호를 대상 수만큼 보내면 오타 한 번으로 재인증이 잠긴다(GateControlReauthAttemptService).
  test('비밀번호가 틀리면 한 번만 확인하고 나머지 대상에는 보내지 않는다', async () => {
    const gateTree = loadGateTree();
    const withPassword = [];
    gateTree.__setPostGateControl((path, gateKey, dtlLaneNo, command, reauthPassword) => {
      if (reauthPassword) withPassword.push(gateKey);
      return Promise.resolve({ ok: false, status: 401, body: { reauthRequired: true } });
    });
    global.window.prompt = vi.fn(() => 'wrong');

    const targets = ['g1', 'g2', 'g3', 'g4', 'g5', 'g6'].map((gateKey) => ({ dtlIp: gateKey, gateKey, dtlLaneNo: 1 }));
    const result = await gateTree.sendBulkOperationCommand(targets, 'CLOSE');

    expect(withPassword).toEqual(['g1']);
    expect(result).toEqual({ reauthFailed: true });
  });

  test('비밀번호가 맞으면 대상마다 한 번씩만 보낸다', async () => {
    const gateTree = loadGateTree();
    const withPassword = [];
    gateTree.__setPostGateControl((path, gateKey, dtlLaneNo, command, reauthPassword) => {
      if (!reauthPassword) return Promise.resolve({ ok: false, status: 401, body: { reauthRequired: true } });
      withPassword.push(gateKey);
      return Promise.resolve({ ok: true, status: 200, body: {} });
    });
    global.window.prompt = vi.fn(() => 'right');

    const targets = ['g1', 'g2', 'g3'].map((gateKey) => ({ dtlIp: gateKey, gateKey, dtlLaneNo: 1 }));
    const promises = await gateTree.sendBulkOperationCommand(targets, 'CLOSE');

    expect(withPassword).toEqual(['g1', 'g2', 'g3']);
    expect((await Promise.all(promises)).every((r) => r.ok)).toBe(true);
  });

  test('재인증이 필요 없으면 첫 대상 응답을 재사용하고 나머지만 전송한다', async () => {
    const gateTree = loadGateTree();
    const calls = [];
    gateTree.__setPostGateControl((path, dtlIp) => {
      calls.push(dtlIp);
      return Promise.resolve({ ok: true, status: 200, body: { message: 'ok' } });
    });

    const targets = [
      { dtlIp: '10.0.0.1', gateKey: '10.0.0.1', dtlLaneNo: 1 },
      { dtlIp: '10.0.0.2', gateKey: '10.0.0.2', dtlLaneNo: 1 },
    ];

    const promises = await gateTree.sendBulkOperationCommand(targets, 'NORMAL');

    expect(calls).toHaveLength(2); // 첫 대상 1회 + 나머지 1회 = 정확히 대상 수만큼.
    expect(promises).toHaveLength(2);
  });
});

describe('sendCommandWithReauth/sendResetWithReauth', () => {
  // 회귀 방지(2026-08-21) — 두 함수가 정의되지 않은 채 호출부에서만 참조되고 있어, DTL 단일 대상
  // 게이트 제어(개방/폐쇄/복구/FREE/역방향 개방/리셋)를 클릭하면 ReferenceError가 동기적으로
  // 던져져 fetch 자체가 나가지 않았다(이력 저장·실행 상태 확인 불가의 원인).
  beforeEach(() => {
    global.window = global.window || {};
  });

  test('sendCommandWithReauth는 /api/gate-control/command로 요청을 보낸다', async () => {
    const gateTree = loadGateTree();
    const calls = [];
    gateTree.__setPostGateControl((path, dtlIp, dtlLaneNo, command, reauthPassword) => {
      calls.push({ path, dtlIp, dtlLaneNo, command, reauthPassword });
      return Promise.resolve({ ok: true, status: 200, body: { message: 'ok' } });
    });

    const result = await gateTree.sendCommandWithReauth('10.0.0.1', 1, 'OPEN');

    expect(calls).toEqual([{ path: '/api/gate-control/command', dtlIp: '10.0.0.1', dtlLaneNo: 1, command: 'OPEN', reauthPassword: undefined }]);
    expect(result).toEqual({ ok: true, status: 200, body: { message: 'ok' } });
  });

  test('sendResetWithReauth는 /api/gate-control/reset으로 요청을 보낸다', async () => {
    const gateTree = loadGateTree();
    const calls = [];
    gateTree.__setPostGateControl((path, dtlIp, dtlLaneNo, command, reauthPassword) => {
      calls.push({ path, dtlIp, dtlLaneNo, command, reauthPassword });
      return Promise.resolve({ ok: true, status: 200, body: { message: 'ok' } });
    });

    const result = await gateTree.sendResetWithReauth('10.0.0.1', 1, 'RESET_MOTOR');

    expect(calls).toEqual([{ path: '/api/gate-control/reset', dtlIp: '10.0.0.1', dtlLaneNo: 1, command: 'RESET_MOTOR', reauthPassword: undefined }]);
    expect(result).toEqual({ ok: true, status: 200, body: { message: 'ok' } });
  });

  test.each([[true, 2, true], [false, 1, false]])('리셋의 모드 확인 응답이 %s이면 %i번 보낸다', async (answer, count, ok) => {
    const gateTree = loadGateTree();
    const confirmed = [];
    gateTree.__setPostGateControl((path, dtlIp, dtlLaneNo, command, password, confirmFire, confirmMode) => {
      confirmed.push(confirmMode);
      return Promise.resolve(confirmMode
        ? { ok: true, status: 202, body: { message: 'ok' } }
        : { ok: false, status: 409, body: { modeConfirmRequired: true, message: '모드 경고' } });
    });
    global.window.confirm = vi.fn(() => answer);

    const result = await gateTree.sendResetWithReauth('10.0.0.1', 1, 'RESET_SYSTEM');

    expect(global.window.confirm).toHaveBeenCalledWith(expect.stringContaining('모드 경고'));
    expect(confirmed).toHaveLength(count);
    expect(result.ok).toBe(ok);
  });

  test('재인증이 필요하면 비밀번호를 프롬프트로 받아 한 번만 자동 재시도한다', async () => {
    const gateTree = loadGateTree();
    const calls = [];
    gateTree.__setPostGateControl((path, dtlIp, dtlLaneNo, command, reauthPassword) => {
      calls.push(reauthPassword);
      if (!reauthPassword) return Promise.resolve({ ok: false, status: 401, body: { reauthRequired: true } });
      return Promise.resolve({ ok: true, status: 200, body: { message: 'ok' } });
    });
    global.window.prompt = vi.fn(() => 'secret');

    const result = await gateTree.sendCommandWithReauth('10.0.0.1', 1, 'CLOSE');

    expect(calls).toEqual([undefined, 'secret']);
    expect(result).toEqual({ ok: true, status: 200, body: { message: 'ok' } });
  });

  test('재인증 프롬프트를 취소하면 재시도하지 않고 실패로 처리한다', async () => {
    const gateTree = loadGateTree();
    const calls = [];
    gateTree.__setPostGateControl((path, dtlIp, dtlLaneNo, command, reauthPassword) => {
      calls.push(reauthPassword);
      return Promise.resolve({ ok: false, status: 401, body: { reauthRequired: true } });
    });
    global.window.prompt = vi.fn(() => null);

    const result = await gateTree.sendCommandWithReauth('10.0.0.1', 1, 'CLOSE');

    expect(calls).toEqual([undefined]); // 재시도 없음.
    expect(result.ok).toBe(false);
  });
});

// 모바일 터치 선택 지원 회귀 방지 — 이전에는 노드를 선택했는지 화면에서 확인할 방법이 전혀
// 없었고(우클릭 메뉴만 내부 변수로 대상을 들고 있었다), 터치 기기는 우클릭 자체가 없어 선택할
// 방법도 없었다. selectNode/nodeKeyOf(선택 표시)와 render()의 재렌더링 후 선택 유지를 검증한다.
describe('selectNode / nodeKeyOf — 선택 표시', () => {
  test('nodeKeyOf는 노드 종류별로 dtl-/grp-/loc- 접두사를 붙인 키를 반환한다', () => {
    const { nodeKeyOf } = loadGateTree();
    const dtl = document.createElement('li');
    dtl.className = 'gt-dtl';
    dtl.setAttribute('data-dtl-id', '7');
    expect(nodeKeyOf(dtl)).toBe('dtl-7');

    const grp = document.createElement('details');
    grp.className = 'gt-grp';
    grp.setAttribute('data-grp-id', '3');
    expect(nodeKeyOf(grp)).toBe('grp-3');

    const loc = document.createElement('details');
    loc.className = 'gt-loc';
    loc.setAttribute('data-loc-id', '1');
    expect(nodeKeyOf(loc)).toBe('loc-1');
  });

  test('선택하면 gt-selected 클래스가 붙고, 다른 노드를 선택하면 이전 선택은 해제된다', () => {
    const { selectNode } = loadGateTree();
    const container = document.createElement('div');
    container.className = 'gate-tree';
    const nodeA = document.createElement('li');
    nodeA.className = 'gt-dtl';
    nodeA.setAttribute('data-dtl-id', '1');
    const nodeB = document.createElement('li');
    nodeB.className = 'gt-dtl';
    nodeB.setAttribute('data-dtl-id', '2');
    container.appendChild(nodeA);
    container.appendChild(nodeB);

    selectNode(nodeA);
    expect(nodeA.classList.contains('gt-selected')).toBe(true);

    selectNode(nodeB);
    expect(nodeA.classList.contains('gt-selected')).toBe(false);
    expect(nodeB.classList.contains('gt-selected')).toBe(true);
  });

  test('render()로 트리를 다시 그려도 이전에 선택한 노드의 표시가 유지된다(폴링 재렌더링 대응)', () => {
    const { render, selectNode } = loadGateTree();
    const container = document.createElement('div');
    container.className = 'gate-tree';
    const tree = [{
      locId: 1, locName: '본관',
      groups: [{
        grpId: 10, grpName: '1층', gateTypeCode: 1,
        details: [{ dtlId: 100, dtlIp: '192.168.0.1', dtlLaneNo: 1, online: true }],
      }],
    }];

    render(container, tree);
    const dtlNode = container.querySelector('[data-node-key="dtl-100"]');
    selectNode(dtlNode);
    expect(dtlNode.classList.contains('gt-selected')).toBe(true);

    // 폴링 주기마다 트리 전체를 다시 그리므로, 동일한 노드가 새 DOM으로 교체된 뒤에도
    // 선택 표시가 이어져야 한다.
    render(container, tree);
    const reRenderedDtlNode = container.querySelector('[data-node-key="dtl-100"]');
    expect(reRenderedDtlNode).not.toBe(dtlNode); // 실제로 새 DOM 노드로 교체됐는지 먼저 확인.
    expect(reRenderedDtlNode.classList.contains('gt-selected')).toBe(true);
  });
});

// Codex 적대적 리뷰 회귀 방지(2026-09-02, medium) — 롱프레스 타이머가 진행 중일 때 두 번째
// 손가락이 닿아 멀티터치(스크롤/핀치)로 전환돼도 타이머가 취소되지 않아, 두 손가락 제스처
// 도중에 최초 노드의 제어 메뉴가 열리고 그 노드가 선택돼버렸다.
describe('롱프레스 중 멀티터치 전환 — 취소되어야 한다', () => {
  function buildTreeContainer(gateTree) {
    const container = document.createElement('div');
    container.className = 'gate-tree';
    document.body.appendChild(container);
    const tree = [{
      locId: 1, locName: '본관',
      groups: [{
        grpId: 10, grpName: '1층', gateTypeCode: 1,
        details: [{ dtlId: 100, dtlIp: '192.168.0.1', dtlLaneNo: 1, online: true }],
      }],
    }];
    gateTree.render(container, tree);
    return container;
  }

  function touchEvent(type, touches) {
    const e = new Event(type, { bubbles: true, cancelable: true });
    e.touches = touches;
    return e;
  }

  beforeEach(() => {
    document.body.innerHTML = '';
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  test('단일 터치로 시작한 롱프레스 중 두 번째 손가락이 닿으면 메뉴가 열리지 않는다', () => {
    const gateTree = loadGateTree();
    const container = buildTreeContainer(gateTree);
    const menu = document.createElement('ul');
    menu.id = 'gate-tree-context-menu';
    menu.style.display = 'none'; // 실제 마크업(dashboard.html)과 동일한 초기 상태.
    document.body.appendChild(menu);

    gateTree.setupContextMenu(container);
    const node = container.querySelector('.gt-dtl');

    node.dispatchEvent(touchEvent('touchstart', [{ clientX: 10, clientY: 10 }]));
    // 두 번째 손가락이 닿아 멀티터치로 전환(스크롤/핀치 등) — touches.length가 더 이상 1이 아니다.
    node.dispatchEvent(touchEvent('touchstart', [{ clientX: 10, clientY: 10 }, { clientX: 50, clientY: 50 }]));

    vi.advanceTimersByTime(600); // 롱프레스 인식 시간(500ms)을 넘겨도.

    expect(node.classList.contains('gt-selected')).toBe(false);
    expect(menu.style.display).toBe('none');
  });

  test('단일 터치를 유지하면 그대로 롱프레스가 인식되어 메뉴가 열린다(회귀 확인)', () => {
    const gateTree = loadGateTree();
    const container = buildTreeContainer(gateTree);
    const menu = document.createElement('ul');
    menu.id = 'gate-tree-context-menu';
    menu.style.display = 'none'; // 실제 마크업(dashboard.html)과 동일한 초기 상태.
    document.body.appendChild(menu);

    gateTree.setupContextMenu(container);
    const node = container.querySelector('.gt-dtl');

    node.dispatchEvent(touchEvent('touchstart', [{ clientX: 10, clientY: 10 }]));
    vi.advanceTimersByTime(600);

    expect(node.classList.contains('gt-selected')).toBe(true);
    expect(menu.style.display).toBe('block');
  });
});

describe('reportBulkCommandResult', () => {
  test('전부 성공하면 N/N대 성공만 표시한다', async () => {
    const { reportBulkCommandResult } = loadGateTree();
    global.document = {
      getElementById: () => null,
      body: { appendChild: vi.fn() },
      createElement: () => ({ style: {} }),
    };
    const el = { style: {}, className: '', textContent: '' };
    global.document.getElementById = () => el;

    await reportBulkCommandResult(
      [Promise.resolve({ ok: true, status: 200, body: {} }), Promise.resolve({ ok: true, status: 200, body: {} })],
      '그룹 "1층"',
      [{ dtlIp: '10.0.0.1', gateKey: '10.0.0.1', dtlLaneNo: 1 }, { dtlIp: '10.0.0.2', gateKey: '10.0.0.2', dtlLaneNo: 1 }],
    );

    expect(el.textContent).toContain('2/2대 성공');
    expect(el.className).toContain('gate-tree-toast-ok');
  });

  // 회귀 방지(2026-08-19 Codex 적대적 리뷰) — "N/M대 성공" 집계만으로는 어떤 게이트가 실패했는지
  // 알 수 없었다. 실패한 게이트의 IP/레인을 텍스트에 나열해야 한다(최대 5건, 초과분은 "외 N건").
  test('일부 실패 시 실패한 게이트의 IP/레인을 나열한다(5건 초과 시 축약)', async () => {
    const { reportBulkCommandResult } = loadGateTree();
    const el = { style: {}, className: '', textContent: '' };
    global.document = { getElementById: () => el };

    const targets = Array.from({ length: 7 }, (_, i) => ({ dtlIp: '10.0.0.' + i, dtlLaneNo: 1 }));
    const promises = targets.map((t, i) =>
      Promise.resolve(i === 0 ? { ok: true, status: 200, body: {} } : { ok: false, status: 500, body: {} }),
    );

    await reportBulkCommandResult(promises, '위치 "본관"', targets);

    expect(el.textContent).toContain('1/7대 성공');
    expect(el.textContent).toContain('외 1건'); // 6건 실패 중 5건만 나열하고 나머지 1건은 축약.
    expect(el.className).toContain('gate-tree-toast-error');
  });
});

describe('setupContextMenu', () => {
  // 회귀 방지(2026-09-02) — showContextMenuForNode가 만드는 target/selected 객체는 `scope`가
  // 아니라 `type` 필드를 쓰는데, 모드 변경/모터 설정 클릭 핸들러는 `selected.scope !== 'dtl'`로
  // 검사하고 있었다. selected.scope는 항상 undefined라 조건이 항상 참이 되어 DTL 노드를 우클릭해도
  // window.location.href 이동이 전혀 일어나지 않았다(2026-08-19 커밋에서 도입된 버그).
  //
  // 이 파일의 다른 describe 블록들이 global.document/global.window를 plain mock 객체로 덮어쓴 채
  // 복원하지 않아 jsdom 환경에 기대기 어렵다 — 그래서 나머지 테스트들과 같은 방식으로, DOM을
  // 최소한의 수동 mock으로 직접 구성해 setupContextMenu의 이벤트 핸들러만 떼어내 검증한다.
  function makeMenu() {
    const handlers = {};
    return {
      style: {},
      offsetWidth: 100,
      offsetHeight: 100,
      addEventListener: (type, handler) => { handlers[type] = handler; },
      querySelector: () => null, // .gate-tree-context-target — 헤더 갱신은 이 테스트와 무관.
      querySelectorAll: () => [], // data-requires-* 필터링 — 항목 표시 여부는 이 테스트와 무관.
      __handlers: handlers,
    };
  }

  function makeDtlNode() {
    const attrs = { 'data-dtl-id': '42', 'data-dtl-ip': '*.*.0.5', 'data-gate-key': 'k5', 'data-dtl-name': '정문 5', 'data-dtl-lane': '1', 'data-gate-type': '1' };
    const classes = new Set(['gt-dtl']);
    return {
      // [mains 병합 시 보완] showContextMenuForNode가 selectNode(node)를 먼저 호출하도록
      // 바뀌었다(모바일 터치 선택 지원, 69a1c37) — selectNode는 node.closest()/classList.add()를
      // 쓰므로, 이 목(mock)도 최소한의 형태로 지원해야 한다.
      classList: { contains: (cls) => classes.has(cls), add: (cls) => classes.add(cls), remove: (cls) => classes.delete(cls) },
      getAttribute: (name) => attrs[name],
      querySelectorAll: () => [],
      closest: () => null,
    };
  }

  function triggerAction(action, { confirm, post } = {}) {
    global.window = { location: { href: '' }, addEventListener: () => {}, confirm };
    const menu = makeMenu();
    global.document = { getElementById: () => menu, addEventListener: () => {} };
    const gateTree = loadGateTree();
    if (post) gateTree.__setPostGateControl(post);

    const containerHandlers = {};
    const container = { addEventListener: (type, handler) => { containerHandlers[type] = handler; } };
    gateTree.setupContextMenu(container);

    const dtlNode = makeDtlNode();
    containerHandlers['contextmenu']({
      target: { closest: () => dtlNode },
      preventDefault: () => {},
      clientX: 10,
      clientY: 10,
    });

    menu.__handlers['click']({
      target: { closest: () => ({ getAttribute: () => action }) },
      preventDefault: () => {},
    });

    return global.window.location.href;
  }

  test('DTL 노드에서 모드 변경을 클릭하면 selected.type을 기준으로 판단해 상세 페이지로 이동한다', () => {
    expect(triggerAction('mode-change')).toBe('/gates/details/42/mode');
  });

  test('DTL 노드에서 모터 설정을 클릭하면 selected.type을 기준으로 판단해 상세 페이지로 이동한다', () => {
    expect(triggerAction('motor-setup')).toBe('/gates/details/42/motor');
  });

  // 리셋 패킷이 장비에서 실제로 동작하므로, 메뉴 클릭 한 번으로 나가면 안 된다.
  test.each(['reset-motor', 'reset-system'])('%s은 확인창에서 취소하면 전송하지 않는다', (action) => {
    const confirm = vi.fn(() => false);
    const post = vi.fn(() => new Promise(() => {}));
    triggerAction(action, { confirm, post });
    expect(confirm).toHaveBeenCalledWith(expect.stringContaining('정문 5 · *.*.0.5 / 레인 1'));
    expect(post).not.toHaveBeenCalled();
  });

  test('화재·비상 해제는 확인한 뒤 해제 API로 보낸다', () => {
    const post = vi.fn(() => new Promise(() => {}));
    triggerAction('clear-alarm', { confirm: () => false, post });
    expect(post).not.toHaveBeenCalled();
    triggerAction('clear-alarm', { confirm: () => true, post });
    expect(post.mock.calls[0].slice(0, 3)).toEqual(['/api/gate-control/alarm-clear', 'k5', '1']);
  });

  test('모터 리셋을 확인하면 RESET_MOTOR를 전송한다', () => {
    const post = vi.fn(() => new Promise(() => {}));
    triggerAction('reset-motor', { confirm: () => true, post });
    expect(post.mock.calls[0].slice(1, 4)).toEqual(['k5', '1', 'RESET_MOTOR']);
  });
});

describe('loadTree — 조회 실패', () => {
  const TREE = [{ locId: 1, locName: '본관', groups: [] }];
  const flush = () => new Promise((resolve) => setTimeout(resolve, 0));
  let container;

  beforeEach(() => {
    global.document = realDocument; // 앞 describe들이 최소 mock으로 바꿔 둔 채 끝난다.
    document.body.innerHTML = '<div id="t" data-loading="true"></div>';
    container = document.getElementById('t');
  });

  test('한 번 그린 뒤 조회에 실패하면 이전 상태가 현재 상태로 보이지 않게 알리고, 성공하면 되돌린다', async () => {
    const { loadTree } = loadGateTree();
    const ok = { ok: true, json: () => Promise.resolve(TREE) };
    global.fetch = vi.fn().mockResolvedValueOnce(ok).mockRejectedValue(new Error('끊김'));
    loadTree(container);
    await flush();
    loadTree(container);
    await flush();
    loadTree(container);
    await flush();

    expect(container.classList.contains('gt-stale')).toBe(true);
    expect(container.querySelectorAll('.gt-stale-notice').length).toBe(1);
    expect(container.textContent).toContain('본관');

    global.fetch = vi.fn().mockResolvedValue(ok);
    loadTree(container);
    await flush();
    expect(container.classList.contains('gt-stale')).toBe(false);
    expect(container.querySelector('.gt-stale-notice')).toBeNull();
  });

  test('첫 조회가 실패한 뒤에도 안내가 남고 트리는 다음 조회에서 그려진다', async () => {
    const { loadTree } = loadGateTree();
    global.fetch = vi.fn().mockRejectedValueOnce(new Error('끊김'))
      .mockResolvedValue({ ok: true, json: () => Promise.resolve(TREE) });
    loadTree(container);
    await flush();
    expect(container.textContent).toContain('불러오지 못했습니다');
    loadTree(container);
    await flush();
    expect(container.textContent).toContain('본관');
  });

  test('응답이 없는 동안 요청을 쌓지 않고, 오래 걸리면 끊고 실패로 알린다', async () => {
    vi.useFakeTimers();
    try {
      const { loadTree } = loadGateTree();
      global.fetch = vi.fn((url, options) => new Promise((resolve, reject) => {
        options.signal.addEventListener('abort', () => reject(new Error('abort')));
      }));
      container.removeAttribute('data-loading');
      loadTree(container);
      loadTree(container);
      expect(global.fetch).toHaveBeenCalledTimes(1);
      await vi.advanceTimersByTimeAsync(15000);
      expect(container.classList.contains('gt-stale')).toBe(true);
      loadTree(container);
      expect(global.fetch).toHaveBeenCalledTimes(2);
    } finally {
      vi.useRealTimers();
    }
  });
});
