-- V1은 배치도 좌표를 NULL 허용으로 만들지만 엔티티는 Int(NULL 불가)라, 좌표 없이 넣은 위치·그룹이
-- 하나라도 있으면 게이트 트리 조회가 실패한다. 운영 계열 DB의 정의(NOT NULL DEFAULT 0)에 맞춘다.
-- 이미 NOT NULL인 DB(운영 계열, 다른 클라이언트와 공유)는 정의를 건드리지 않는다. MODIFY는 컬럼 정의를
-- 통째로 바꿔 COMMENT까지 덮어쓰므로, NULL을 허용하는 컬럼이 남아 있을 때만 실행한다.
UPDATE `tb_gate_loc` SET `loc_x` = IFNULL(`loc_x`, 0), `loc_y` = IFNULL(`loc_y`, 0)
 WHERE `loc_x` IS NULL OR `loc_y` IS NULL;
UPDATE `tb_gate_grp` SET `grp_x` = IFNULL(`grp_x`, 0), `grp_y` = IFNULL(`grp_y`, 0)
 WHERE `grp_x` IS NULL OR `grp_y` IS NULL;

SET @loc_nullable := (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE()
  AND table_name = 'tb_gate_loc' AND column_name IN ('loc_x', 'loc_y') AND is_nullable = 'YES');
EXECUTE IMMEDIATE IF(@loc_nullable > 0,
  'ALTER TABLE `tb_gate_loc`
     MODIFY COLUMN `loc_x` int(11) NOT NULL DEFAULT 0 COMMENT ''배치도 X 좌표'',
     MODIFY COLUMN `loc_y` int(11) NOT NULL DEFAULT 0 COMMENT ''배치도 Y 좌표''',
  'DO 0');

SET @grp_nullable := (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE()
  AND table_name = 'tb_gate_grp' AND column_name IN ('grp_x', 'grp_y') AND is_nullable = 'YES');
EXECUTE IMMEDIATE IF(@grp_nullable > 0,
  'ALTER TABLE `tb_gate_grp`
     MODIFY COLUMN `grp_x` int(11) NOT NULL DEFAULT 0,
     MODIFY COLUMN `grp_y` int(11) NOT NULL DEFAULT 0',
  'DO 0');
