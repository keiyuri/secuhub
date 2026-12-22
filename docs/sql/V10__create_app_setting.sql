-- 관리자 화면에서 바꾸는 설정 저장소(현재: 보존 정리 자동 삭제 실행 여부).
-- 새 테이블만 추가하므로 같은 DB를 쓰는 다른 클라이언트에는 영향이 없다.
CREATE TABLE IF NOT EXISTS tb_app_setting (
    setting_key   VARCHAR(100) NOT NULL,
    setting_value VARCHAR(255) NOT NULL,
    mod_user      VARCHAR(50)  NOT NULL,
    mod_date      DATETIME     NOT NULL,
    PRIMARY KEY (setting_key)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;
