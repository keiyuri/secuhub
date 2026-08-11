# 인수인계 노트 (다음 세션용)

작성일: 2026-08-11. 이 브랜치(`claude/sr-speed-client-conversion-31ee6e`)에서 진행된
`SR_Speed_Client`→`secuhub` 이식 작업의 현재 상태와, 다음 세션에서 그대로 이어받을 수 있도록
남은 작업을 정리한다. 배경/설계 근거는 `README.md`와 계획서(`.claude/plans/...`, 이 워크트리에는
없음 — 원본 저장소 쪽 확인 필요)를 먼저 참고할 것.

## 0. 지금 당장 확인할 것

- **커밋 안 됨**: 아래 변경 사항은 전부 워킹트리에만 있고 커밋되지 않았다(`git log`상 마지막
  커밋은 최초 커밋 `eb5ddb4` 뿐). 다음 세션 시작 시 `git status --short`로 유실 여부부터 확인하고,
  아직 남아 있다면 Conventional Commits(한국어)로 커밋할지 사용자에게 먼저 확인할 것.
- **⚠ 개발 전용 자동 로그인이 켜질 수 있는 상태로 존재한다**: 아래 1.4절 필독. 운영 배포 전
  반드시 원복해야 하는 항목이라 가장 먼저 적어 둔다.

## 1. 이번 세션에서 완료된 작업

### 1.1 라운드 1~2 (이전 세션, 이미 검증 완료)
`PacketDiffer`/`SpeedGatePacketDecoder`/`SpeedGatePacketCodec`, `GateConnectionRegistryImpl`
재연결 레이스 가드, `GateDbWriteQueue` 파티션 큐, `DefaultGatePacketHandler` 레인 연결 판정,
대시보드 SmallBox/사이드바 메뉴 "준비중" 처리, 로그인 실패 메시지 등 — README 본문과
git diff에 상세 근거 주석이 남아 있으므로 재검토 시 코드 주석부터 읽을 것.

### 1.2 라운드 3 — `tb_net_state` 부분 매핑 수정
- `NetState.kt`/`GateDetail.kt`에 스키마엔 있었지만 엔티티에 없던 필드(`dtl_id`, `dtl_type`,
  `dtl_no`, `dtl_ping`, `server_cd`, `reg_date`) 매핑 추가.
- `GateConnectionRegistryImpl.enqueueNetStateUpdate`가 `loc_id`/`grp_id`를 하드코딩 `(0,0)` 대신
  `GateDetailRepository.findByDtlIpAndDtlLaneNo` 실조회로 채우도록 수정. `server_ip`도
  `InetAddress.getLocalHost()`로 채움(멀티 인스턴스 배포 시 설정 키로 교체 필요 — TODO 남김).
- `dtl_ping`/`server_cd`는 채울 근거(ping 메커니즘, 클러스터 인스턴스 코드)가 없어 의도적으로
  `null` 유지, TODO 주석으로 이유 명시.

### 1.3 Codex adversarial review 대응 (완료)
- **[high] 큐 드롭 시 `onFailed` 미호출** — `GateDbWriteQueue.enqueue()`가 큐 포화/종료로 작업을
  드롭할 때 `task.onFailed`를 호출하지 않아, 낙관적으로 갱신해 둔 캐시가 영영 안 돌아오는 결함.
  드롭 분기에 `onFailed` 호출 추가, `GateDbWriteQueueTest.kt` 신규 작성으로 재현 고정.
- **[high] 상태 패킷에서 사라진 레인이 offline으로 기록 안 됨** — `DefaultGatePacketHandler`가
  `replaceLaneNumbers()` 전에 이전 스냅샷을 떠서 사라진 레인을 찾아 offline으로 추가 enqueue하도록
  수정. `DefaultGatePacketHandlerTest.kt`에 회귀 테스트 추가.
- 두 건 모두 `./gradlew.bat clean build` 그린 확인 완료.

### 1.4 ⚠ 개발 전용 자동 로그인 (임시 조치, 사용자 명시 요청으로 추가)
화면 이식 작업 동안 로그인을 반복하지 않도록 만든 기능. **반드시 작업 종료 시 원복해야 한다.**

- 신규: `securance-web/.../security/DevAutoLoginFilter.kt` — `securance.security.dev-auto-login-enabled=true`일
  때만 빈으로 존재(`@ConditionalOnProperty`)하며, 인증 안 된 요청에 `ROLE_ADMIN` 토큰을 직접 심는다.
  `tb_users` 조회 없음 — DB에 admin 계정이 없어도 동작.
- `SecurityConfig.kt`가 `ObjectProvider<DevAutoLoginFilter>`로 선택 주입받아, 존재할 때만 폼 로그인
  필터 앞에 끼워 넣음. 플래그 꺼지면 기존 폼 로그인 동작과 완전히 동일.
- 기본값은 **어디서나 false**: `application.yml`(전역 기본), `application-prod.yml`(운영 재확인).
  **`application-local.yml.example`에서만 `true`로 켜져 있음** — 이걸 복사해 쓰는 로컬 개발자는
  자동으로 이 기능이 켜진 채 시작하게 된다는 뜻.
- **되돌리는 방법** (화면 이식이 끝나는 시점에 다음 세션이 반드시 수행):
  1. `application-local.yml.example`의 `securance.security.dev-auto-login-enabled: true` 줄 제거
     (또는 `false`로).
  2. 실제로 생성해 쓰고 있는 `application-local.yml`(gitignore 대상, 이 diff엔 안 잡힘)도 확인해서
     같이 되돌릴 것 — 로컬 파일이라 이 diff만 봐서는 안 보인다.
  3. `DevAutoLoginFilter.kt` 삭제, `SecurityConfig.kt`의 관련 배선(`ObjectProvider` 주입, `ifAvailable`
     블록) 제거하고 순수 폼 로그인만 남긴다.
  4. `README.md`의 "⚠ 개발 전용 임시 조치" 섹션도 함께 삭제.
  - README에도 동일한 체크리스트를 남겨 뒀다.

## 2. 검증 상태

- `./gradlew.bat clean build` — 최종 확인 시점 **BUILD SUCCESSFUL**, 전 모듈 회귀 없음.
- **미검증(환경에 실 MariaDB 없어 확인 불가, 다음 세션에서 로컬 DB로 확인 필요)**:
  - `tb_net_state` 실제 쓰기 시 `loc_id`/`grp_id`/`dtl_id`/`dtl_type`/`dtl_no`/`server_ip`가
    기대대로 채워지는지 (라운드 3 수정 사항의 end-to-end 확인).
  - 로그인 실패 메시지가 실제 브라우저에서 `login.html`에 정상 렌더링되는지.
  - `DevAutoLoginFilter` 켰을 때 실제로 로그인 화면을 안 거치고 대시보드가 뜨는지, 로그아웃 버튼
    누르면 어떻게 되는지(의도상 다음 요청에서 즉시 재로그인됨 — 정상 동작임을 코드 주석에 명시해 둠).

## 3. 남은 백로그 — 대형 화면 이식 (아직 미착수)

`README.md`의 "1차 스캐폴드 범위 밖" 절이 최신 근거 문서다. 규모가 커서 이번 세션에서
착수하지 않았고, 매번 사용자 확인을 받고 진행하기로 했었다. 다음 세션 시작 시 아래 순서로
우선순위를 제안하되, **시작 전 사용자에게 어느 화면부터 할지 재확인할 것** (지금까지의 대화
패턴상 이 규모의 작업은 매번 명시적 합의를 받아 왔음).

### 제안 우선순위
1. **대시보드 파샬 클래스** (`SR_F_DashBoard`의 `TreeView`/`MapIcon`/`DataGrid`/`GateControl`/
   `Menu`/`Window`) — 이미 부분 구현된 대시보드(SmallBox, 오류 목록)의 직접 연장선이라 문맥
   전환 비용이 가장 적다. 특히 `TreeView`(위치/그룹/장비 트리 + 연결상태 아이콘)가 다른 화면들의
   전제가 되는 경우가 많아 먼저 볼 가치가 있다.
2. **조회 전용 화면** (`SR_F_ViewAccess`, `SR_F_ViewEvent`, `SR_F_ViewLog`, `SR_F_ViewUser`,
   `SR_F_Warning`) — 제어 명령이 없는 읽기 전용이라 리스크가 낮고, `DataGrid` 파샬을 만들면
   재사용 가능.
3. **설정 화면** (`SR_F_SetupGateGroup`, `SR_F_SetupLocation`, `SR_F_SetupSchedule`) — CRUD 위주,
   `GateGroup`/`GateLocation` 엔티티가 이미 있어 서비스/리포지토리 레이어는 대부분 존재.
4. **제어 화면** (`SR_F_GateControl`, `SR_F_GateInitMotor`, `SR_F_GateReset`, `SR_F_Overlay`,
   `SR_F_Schedule`) — `GateControlService`(QUEUED/DIRECT)가 아직 없음(README 미착수 목록) —
   이 화면들보다 서비스 계층을 먼저 만들어야 함.
5. **팝업 4종** (`SR_P_GateModeChange`, `SR_P_GateSetupMotor`, `SR_P_Holiday`, `SR_P_Timezone`) —
   각 설정/제어 화면에 종속되므로 해당 화면 작업과 묶어서 처리하는 편이 자연스러움.

### 화면 이외의 남은 항목 (README 원문 그대로, 우선순위 미정 — 필요 시 사용자와 논의)
- 로그(Log) 처리 전체 — 신규 설계 필요(`LogEventCodec`, `GateLogService`).
- Turn Gate / Fast Gate 프로토콜 코덱 — 규격 문서 미확보, 확장 지점만 마련됨.
- `tb_data_rcv`/`tb_data_rcv_anal` 등 나머지 DB 쓰기 파이프라인.
- `SendControlJob`/`ReqStatusJob` — `NetCheckJob` 패턴 재사용해서 추가.
- 클라이언트측 Quartz 잡 나머지(`ErrorLoad`/`EventLoad`/`GroupIconRefresh`) — Quartz 잡보다
  폴링/SSE가 나을지 먼저 검토.
- `GateControlService`(QUEUED/DIRECT) — 제어 화면 작업 시 필요.
- 위젯 추가/삭제 UI, 순서 영속화 API.
- React/Next.js 프론트엔드 전환 — 아직 범위 밖.
- bootstrap-icons 폰트 자산 — 라이선스상 미포함, 받아서 넣기만 하면 됨.
- Docker 컨테이너화 — 명시적 후속 과제.
- 나머지 엔티티(`tb_time`, `tb_calendar`, `tb_log`, `tb_data_rcv_motor/ctrl`, `tb_data_init`) —
  `V2__...` Flyway 마이그레이션으로 추가.

## 4. 다음 세션 시작 체크리스트

1. `git status --short` / `git diff --stat`로 이 워크트리에 이 문서가 설명하는 변경이 그대로
   있는지 확인 (유실/충돌 여부).
2. `./gradlew.bat clean build`로 그린 상태부터 재확인.
3. 위 0절의 커밋 여부, 1.4절의 자동 로그인 원복 필요 여부를 사용자에게 먼저 확인.
4. 3절 백로그 중 어느 항목부터 진행할지 사용자에게 확인 후 착수.
