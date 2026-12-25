package kr.co.securance.secuhub.protocol

/**
 * 제어 본문 리셋 칸(20~27)의 배치. GateControl의 `RESET_CTRL_LAYOUT`, SecurePro의 `Server:ResetLayout`과 같은 뜻이다.
 *
 * 기본은 프로토콜 문서를 따르는 [SPEC]이다. 두 제품의 기본값은 LEGACY이므로, 옛 방식만 읽는 펌웨어가 있는 현장은 설정으로 바꾼다.
 */
enum class ResetLayout {
    /** 20번 바이트에 리셋 종류(AC=1, OS=2, SS=3, MT=4, MB=5)를 싣는다. */
    LEGACY,

    /** 프로토콜 문서 방식. 항목별 칸에 0x01을 싣는다. 문서에 칸이 없는 센서 리셋은 AC 전원 칸으로 대신한다. */
    SPEC,
}
