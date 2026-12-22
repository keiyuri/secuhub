-- 제어 명령 실패 값을 F에서 X로 통일한다(GateControl - Net10와 같은 값).
-- 적용하지 않으면 기존 F 행은 보존 정리 대상에서 빠지고 이력 화면에서 "F"로 보인다.
-- 앱을 새 버전으로 바꾼 뒤 적용한다. 다시 실행해도 안전하다.
UPDATE tb_data_snd SET chk_yn = 'X' WHERE chk_yn = 'F';
