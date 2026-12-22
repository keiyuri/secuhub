-- 카메라 주소 화면이 게이트별 주소를 읽는다. 원본 시스템 DB에는 있는 컬럼이지만 V1에는 빠져 있었다.
-- 이미 있으면 아무것도 하지 않는다.
ALTER TABLE `tb_gate_dtl` ADD COLUMN IF NOT EXISTS `rtsp_addr` varchar(200) DEFAULT NULL;

-- 카메라 주소 저장은 mod_user도 함께 갱신한다. V1로 만든 DB에는 게이트 테이블에 이 컬럼이 없다.
ALTER TABLE `tb_gate_grp` ADD COLUMN IF NOT EXISTS `mod_user` varchar(20) DEFAULT NULL;
ALTER TABLE `tb_gate_dtl` ADD COLUMN IF NOT EXISTS `mod_user` varchar(20) DEFAULT NULL;
