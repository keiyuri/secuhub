// 카메라 보기 화면(templates/cameras/view.html). <img>에 MJPEG 주소를 바로 걸면 끊겨도 마지막 화면이
// 그대로 남아 실시간으로 오인할 수 있다. 게이트를 제어하는 화면이라 프레임을 직접 읽고, 끊기면 알린다.
(function () {
  // 서버가 HLS 재생목록(10초)과 ffmpeg 시작(30초)을 기다리는 시간보다 길어야 한다.
  var FIRST_FRAME_TIMEOUT_MS = 45000;
  var STALL_TIMEOUT_MS = 8000;
  var MAX_BUFFER = 10 * 1024 * 1024;
  var KEEP_ALIVE_MS = 60000;

  function headerEnd(buffer) {
    for (var i = 0; i + 3 < buffer.length; i++) {
      if (buffer[i] === 13 && buffer[i + 1] === 10 && buffer[i + 2] === 13 && buffer[i + 3] === 10) return i + 4;
    }
    return -1;
  }

  function createMjpegParser(onFrame) {
    var buffer = new Uint8Array(0);
    return {
      push: function (chunk) {
        var next = new Uint8Array(buffer.length + chunk.length);
        next.set(buffer);
        next.set(chunk, buffer.length);
        buffer = next;
        for (;;) {
          var start = headerEnd(buffer);
          if (start < 0) break;
          var header = String.fromCharCode.apply(null, buffer.subarray(0, start));
          var match = /content-length:\s*(\d+)/i.exec(header);
          if (!match) {
            buffer = buffer.slice(start);
            continue;
          }
          var end = start + Number(match[1]);
          if (buffer.length < end) break;
          onFrame(buffer.slice(start, end));
          buffer = buffer.slice(end);
        }
        if (buffer.length > MAX_BUFFER) buffer = new Uint8Array(0);
      },
    };
  }

  function reconnectDelay(attempt) {
    return Math.min(1000 * Math.pow(2, attempt), 15000);
  }

  // 영상은 요청 하나가 계속 이어져, 보고만 있으면 서버는 아무 활동이 없다고 보고 세션을 만료시킨다.
  // 프레임이 실제로 나오는 동안에만 알려, 중지했거나 끊긴 화면은 평소대로 만료되게 한다.
  // idleLimitMs가 0보다 크면 그동안 아무 입력이 없는 화면(자리를 비운 화면)은 알리지 않아 세션이 만료된다.
  function createKeepAlive(ping, now, idleLimitMs) {
    var last = now();
    var input = now();
    var tick = function () {
      if (now() - last < KEEP_ALIVE_MS) return;
      if (idleLimitMs > 0 && now() - input > idleLimitMs) return;
      last = now();
      ping();
    };
    tick.touch = function () { input = now(); };
    return tick;
  }

  function createPlayer(options) {
    var fetchStream = options.fetch || window.fetch.bind(window);
    var generation = 0;
    var attempt = 0;
    var timer = null;
    var controller = null;

    function disconnect() {
      generation++;
      clearTimeout(timer);
      if (controller) controller.abort();
      controller = null;
    }

    function fail(reason, retry) {
      disconnect();
      if (!retry) {
        options.onStatus(reason, false);
        return;
      }
      var delay = reconnectDelay(attempt++);
      options.onStatus(reason + ' ' + delay / 1000 + '초 후 다시 연결합니다.', false);
      timer = setTimeout(connect, delay);
    }

    function watch(ms) {
      clearTimeout(timer);
      timer = setTimeout(function () { fail('영상이 멈췄습니다.', true); }, ms);
    }

    function connect() {
      disconnect();
      var current = generation;
      controller = new AbortController();
      options.onStatus('연결 중...', false);
      watch(FIRST_FRAME_TIMEOUT_MS);

      var parser = createMjpegParser(function (frame) {
        if (current !== generation) return;
        attempt = 0;
        watch(STALL_TIMEOUT_MS);
        options.onFrame(frame);
        options.onStatus('재생 중', true);
      });

      fetchStream(options.url, { signal: controller.signal, credentials: 'same-origin', cache: 'no-store' })
        .then(function (res) {
          if (current !== generation) return null;
          if (res.redirected) {
            fail('로그인이 만료됐습니다. 다시 로그인하세요.', false);
            return null;
          }
          if (!res.ok) {
            var plain = (res.headers.get('Content-Type') || '').indexOf('text/plain') === 0;
            return (plain ? res.text() : Promise.resolve('영상을 열지 못했습니다(' + res.status + ').'))
              .then(function (message) {
                if (current === generation) fail(message, res.status !== 403 && res.status !== 404);
              });
          }
          var reader = res.body.getReader();
          function pump() {
            return reader.read().then(function (result) {
              if (current !== generation) return null;
              if (result.done) {
                fail('영상이 끊겼습니다.', true);
                return null;
              }
              parser.push(result.value);
              return pump();
            });
          }
          return pump();
        })
        .catch(function () {
          if (current === generation) fail('영상 연결에 실패했습니다.', true);
        });
    }

    return {
      start: function () {
        attempt = 0;
        connect();
      },
      stop: function () {
        disconnect();
        options.onStatus('중지됨', false);
      },
    };
  }

  // 로그인이 끝나면 로그인 화면으로 보내지거나, 세션과 함께 CSRF 토큰이 사라져 403 오류가 온다.
  // 게이트 제어 API가 직접 내는 401(재인증)·403(권한 범위 밖)에는 result가 있어 그것으로 구별한다.
  function readCommandResponse(res) {
    var expired = { ok: false, sessionExpired: true, body: {} };
    if (res.redirected) return Promise.resolve(expired);
    var denied = res.status === 401 || res.status === 403;
    if ((res.headers.get('Content-Type') || '').indexOf('json') < 0) {
      return Promise.resolve(denied ? expired : { ok: false, body: { message: '응답을 읽지 못했습니다(' + res.status + ').' } });
    }
    return res.json().then(function (body) {
      return denied && !body.result ? expired : { ok: res.ok, body: body };
    });
  }

  // 레인마다 순서대로 보낸다. 틀린 비밀번호를 레인 수만큼 반복하면 계정이 잠길 수 있어 한 번 실패하면 멈춘다.
  async function sendGateCommands(lanes, command, deps) {
    var password = null;
    var sent = 0;
    var failures = [];
    for (var i = 0; i < lanes.length; i++) {
      var lane = lanes[i];
      var confirmFire = false;
      for (;;) {
        var response;
        try {
          response = await deps.post(lane, command, password, confirmFire);
        } catch (e) {
          failures.push(lane.name + ': 요청에 실패했습니다.');
          break;
        }
        if (response.sessionExpired) {
          failures.push('로그인이 만료됐거나 권한이 없습니다. 새로고침해 다시 로그인하세요.');
          return { sent: sent, failures: failures };
        }
        var body = response.body || {};
        if (body.reauthRequired) {
          // 비밀번호를 처음 받은 경우만 같은 레인을 다시 보낸다.
          if (password === null) {
            password = deps.prompt('게이트 제어 재인증 — 비밀번호를 입력하세요.') || '';
            if (password) continue;
            failures.push('재인증하지 못해 남은 게이트에는 보내지 않았습니다.');
          } else {
            failures.push('재인증에 실패해 남은 게이트에는 보내지 않았습니다.');
          }
          return { sent: sent, failures: failures };
        }
        if (body.fireConfirmRequired && !confirmFire && deps.confirm(body.message + '\n그래도 명령을 보내시겠습니까?')) {
          confirmFire = true;
          continue;
        }
        if (response.ok) sent++;
        else failures.push(lane.name + ': ' + (body.message || '실패'));
        break;
      }
    }
    return { sent: sent, failures: failures };
  }

  function initView(root) {
    var image = root.querySelector('.camera-frame');
    var status = root.querySelector('.camera-status');
    var frameUrl = null;
    var keepAlive = createKeepAlive(function () {
      // 실패해도 영상에는 영향이 없다 — 로그인이 끝났으면 서버가 영상을 끊는다.
      fetch(root.getAttribute('data-keepalive-url'), { credentials: 'same-origin', cache: 'no-store' }).catch(function () {});
    }, Date.now, Number(root.getAttribute('data-keepalive-idle-minutes') || 0) * 60000);
    ['pointerdown', 'pointermove', 'keydown'].forEach(function (type) {
      document.addEventListener(type, keepAlive.touch, { passive: true });
    });
    var player = createPlayer({
      url: root.getAttribute('data-stream-url'),
      onFrame: function (frame) {
        var next = URL.createObjectURL(new Blob([frame], { type: 'image/jpeg' }));
        image.src = next;
        if (frameUrl) URL.revokeObjectURL(frameUrl);
        frameUrl = next;
        keepAlive();
      },
      onStatus: function (text, live) {
        if (status.textContent !== text) status.textContent = text;
        image.classList.toggle('camera-stale', !live);
      },
    });
    root.querySelector('.camera-connect').addEventListener('click', player.start);
    root.querySelector('.camera-stop').addEventListener('click', player.stop);
    window.addEventListener('pagehide', player.stop);
    player.start();
  }

  function initControls(panel) {
    var select = panel.querySelector('.camera-target');
    var result = panel.querySelector('.camera-result');
    var lanes = Array.prototype.map.call(panel.querySelectorAll('.camera-lane'), function (el) {
      return {
        name: el.getAttribute('data-name'),
        gateKey: el.getAttribute('data-gate-key'),
        laneNo: el.getAttribute('data-lane'),
        reverse: el.getAttribute('data-reverse') === 'true',
      };
    });
    var buttons = panel.querySelectorAll('[data-command]');
    var reverseButton = panel.querySelector('[data-command="REVERSE_OPEN"]');

    function targets() {
      return select.value === '' ? lanes : [lanes[Number(select.value)]];
    }

    function updateReverse() {
      reverseButton.hidden = !targets().some(function (l) { return l.reverse; });
    }

    function post(lane, command, password, confirmFire) {
      var params = new URLSearchParams({ gateKey: lane.gateKey, dtlLaneNo: lane.laneNo, command: command });
      if (password) params.append('reauthPassword', password);
      if (confirmFire) params.append('confirmFire', 'true');
      var headers = { 'Content-Type': 'application/x-www-form-urlencoded' };
      headers[document.querySelector('meta[name="_csrf_header"]').content] = document.querySelector('meta[name="_csrf"]').content;
      return fetch('/api/gate-control/command', { method: 'POST', headers: headers, body: params.toString() })
        .then(readCommandResponse);
    }

    Array.prototype.forEach.call(buttons, function (button) {
      button.addEventListener('click', function () {
        var command = button.getAttribute('data-command');
        var chosen = targets().filter(function (l) { return command !== 'REVERSE_OPEN' || l.reverse; });
        var label = chosen.length === 1 ? chosen[0].name : '게이트 ' + chosen.length + '대';
        // 영상 옆 버튼은 잘못 누르기 쉬워 모든 명령을 확인받는다.
        if (!window.confirm(label + "에 '" + button.textContent.trim() + "' 명령을 보냅니다. 계속하시겠습니까?")) return;
        Array.prototype.forEach.call(buttons, function (b) { b.disabled = true; });
        result.textContent = '전송 중...';
        sendGateCommands(chosen, command, {
          post: post,
          prompt: window.prompt.bind(window),
          confirm: window.confirm.bind(window),
        }).then(function (outcome) {
          result.textContent = [outcome.sent + '대에 명령을 보냈습니다.'].concat(outcome.failures).join('\n');
        }).catch(function () {
          result.textContent = '명령 결과를 확인하지 못했습니다. 제어 명령 이력을 확인하세요.';
        }).finally(function () {
          Array.prototype.forEach.call(buttons, function (b) { b.disabled = false; });
        });
      });
    });
    select.addEventListener('change', updateReverse);
    updateReverse();
  }

  if (typeof document !== 'undefined') {
    var view = document.querySelector('.camera-view');
    if (view) initView(view);
    var panel = document.querySelector('.camera-controls');
    if (panel) initControls(panel);
  }

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = {
      createMjpegParser: createMjpegParser,
      reconnectDelay: reconnectDelay,
      createPlayer: createPlayer,
      createKeepAlive: createKeepAlive,
      sendGateCommands: sendGateCommands,
      readCommandResponse: readCommandResponse,
    };
  }
})();
