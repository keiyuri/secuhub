-- 저장 프로시저/함수 생성 스크립트 (개발 DB securance_gate 2026-11-05 기준 덤프, 프로시저 17 + 함수 21).
-- 앱은 기동 시 이 객체들을 만들지 않는다. 기동 점검(DbSchemaStartupChecker)이 누락을 보고하면
-- DBA가 수동 적용한다:  mariadb -h <host> -P <port> -u <dba> -p securance_gate < routines.sql
-- 모든 객체는 CREATE ... IF NOT EXISTS 이므로 이미 있는 객체는 건드리지 않고 없는 것만 생성한다
-- (기존 객체를 갱신하려면 DBA가 직접 DROP 후 적용). DEFINER는 제거해 적용 계정이 소유자가 된다.
-- 선행 조건: 테이블/시퀀스(V1__init_schema.sql)와 뷰가 존재해야 실행 시 오류가 없다.
-- 덤프와 다른 점: usp_process_analysis_v4의 모터 장애 해제 조건은 두 모터가 모두 정상일 때(AND)로 고쳤다(원본은 OR라 한쪽 모터 고장이 바로 해제됐다).
-- 이미 이 프로시저가 있는 DB는 이 파일로 바뀌지 않는다. 앱은 이 프로시저를 호출하지 않으며, 같은 DB를 GateControl 서버가 쓰면
-- GateControl 저장소의 docs/db/setup 08번 이후 스크립트를 적용한다(안전 센서 설명·화재 수동 해제 등 그 뒤의 보정도 거기에만 있다).
-- 이 저장소의 V1~V10만으로 만든 DB에서는 usp_process_analysis_v4가 실행되지 않는다(tb_data_rcv_anal.fire_close_yn 등이 없다). 이 프로시저를 쓰려면 GateControl 스크립트로 DB를 만든다.
-- Flyway V2 임시 헬퍼 _v2_fail_on_baseline_drift는 포함하지 않는다(더 이상 필요 없음).


/*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;
/*!40101 SET @OLD_CHARACTER_SET_RESULTS=@@CHARACTER_SET_RESULTS */;
/*!40101 SET @OLD_COLLATION_CONNECTION=@@COLLATION_CONNECTION */;
/*!40101 SET NAMES utf8mb4 */;
/*!40103 SET @OLD_TIME_ZONE=@@TIME_ZONE */;
/*!40103 SET TIME_ZONE='+00:00' */;
/*!40014 SET @OLD_UNIQUE_CHECKS=@@UNIQUE_CHECKS, UNIQUE_CHECKS=0 */;
/*!40014 SET @OLD_FOREIGN_KEY_CHECKS=@@FOREIGN_KEY_CHECKS, FOREIGN_KEY_CHECKS=0 */;
/*!40101 SET @OLD_SQL_MODE=@@SQL_MODE, SQL_MODE='NO_AUTO_VALUE_ON_ZERO' */;
/*M!100616 SET @OLD_NOTE_VERBOSITY=@@NOTE_VERBOSITY, NOTE_VERBOSITY=0 */;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_DescError`(`iAnlzID` INT,
	`vGateIP` VARCHAR(50)
) RETURNS text CHARSET utf8mb4 COLLATE utf8mb4_general_ci
    SQL SECURITY INVOKER
    COMMENT 'Error 내용을 Concat으로 반환'
BEGIN

DECLARE ERR_DESC TEXT;

    
    SELECT CONCAT_WS(', ', 
               NULLIF(CASE WHEN DESC_OPERATION01 = 'S00' THEN '운영 센서 0번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_OPERATION02 = 'S01' THEN '운영 센서 1번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_OPERATION03 = 'S02' THEN '운영 센서 2번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_OPERATION04 = 'S03' THEN '운영 센서 3번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_SAFETY01    = 'S04' THEN '안전 센서 1번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_SAFETY02    = 'S05' THEN '안전 센서 2번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_SAFETY03    = 'S06' THEN '안전 센서 3번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_SAFETY04    = 'S07' THEN '안전 센서 4번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_OPERATION05 = 'S08' THEN '운영 센서 4번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_OPERATION06 = 'S09' THEN '운영 센서 5번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_OPERATION07 = 'S10' THEN '운영 센서 6번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_OPERATION08 = 'S11' THEN '운영 센서 7번 장애 발생' ELSE '' END, ''),
               NULLIF(DESC_GATE_STATUS09, ''),
               NULLIF(DESC_GATE_STATUS10, ''),
               NULLIF(DESC_GATE_STATUS11, '')
           ) INTO ERR_DESC
      FROM TB_DATA_RCV_ANAL
     WHERE ANAL_ID = iAnlzID 
       AND DTL_IP = vGateIP
     LIMIT 1; 

    RETURN TRIM(ERR_DESC);

END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_uca1400_ai_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_DescErrorAt`(`iAnlzID` INT,
	`vGateIP` VARCHAR(50),
	`iAnlzDate` VARCHAR(20)
) RETURNS text CHARSET utf8mb4 COLLATE utf8mb4_general_ci
    SQL SECURITY INVOKER
    COMMENT 'Error 내용을 Concat으로 반환 (일시 지정: 월 파티션 프루닝)'
BEGIN

DECLARE ERR_DESC TEXT;

    
    SELECT CONCAT_WS(', ', 
               NULLIF(CASE WHEN DESC_OPERATION01 = 'S00' THEN '운영 센서 0번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_OPERATION02 = 'S01' THEN '운영 센서 1번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_OPERATION03 = 'S02' THEN '운영 센서 2번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_OPERATION04 = 'S03' THEN '운영 센서 3번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_SAFETY01    = 'S04' THEN '안전 센서 1번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_SAFETY02    = 'S05' THEN '안전 센서 2번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_SAFETY03    = 'S06' THEN '안전 센서 3번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_SAFETY04    = 'S07' THEN '안전 센서 4번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_OPERATION05 = 'S08' THEN '운영 센서 4번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_OPERATION06 = 'S09' THEN '운영 센서 5번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_OPERATION07 = 'S10' THEN '운영 센서 6번 장애 발생' ELSE '' END, ''),
               NULLIF(CASE WHEN DESC_OPERATION08 = 'S11' THEN '운영 센서 7번 장애 발생' ELSE '' END, ''),
               NULLIF(DESC_GATE_STATUS09, ''),
               NULLIF(DESC_GATE_STATUS10, ''),
               NULLIF(DESC_GATE_STATUS11, '')
           ) INTO ERR_DESC
      FROM TB_DATA_RCV_ANAL
     WHERE ANAL_ID = iAnlzID
       AND ANAL_DATE = iAnlzDate 
       AND DTL_IP = vGateIP
     LIMIT 1; 

    RETURN TRIM(ERR_DESC);

END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_DescEvent`(`iAnlzID` INT,
	`vGateIP` VARCHAR(50),
	`vExpEvt` VARCHAR(50)
) RETURNS text CHARSET utf8mb4 COLLATE utf8mb4_general_ci
    SQL SECURITY INVOKER
    COMMENT 'Event 설명 append'
BEGIN

DECLARE EVT_DESC TEXT;

    SELECT CONCAT_WS(', ',
            IF(FIND_IN_SET('1', vExpEvt) > 0,  NULLIF(DESC_GATE_STATUS01, ''), NULL),
            IF(FIND_IN_SET('2', vExpEvt) > 0,  NULLIF(DESC_GATE_STATUS02, ''), NULL),
            IF(FIND_IN_SET('3', vExpEvt) > 0,  NULLIF(DESC_GATE_STATUS03, ''), NULL),
            IF(FIND_IN_SET('4', vExpEvt) > 0,  NULLIF(DESC_GATE_STATUS04, ''), NULL),
            IF(FIND_IN_SET('5', vExpEvt) > 0,  NULLIF(DESC_GATE_STATUS05, ''), NULL),
            IF(FIND_IN_SET('6', vExpEvt) > 0,  NULLIF(DESC_GATE_STATUS06, ''), NULL),
            IF(FIND_IN_SET('7', vExpEvt) > 0,  NULLIF(DESC_GATE_STATUS07, ''), NULL),
            IF(FIND_IN_SET('8', vExpEvt) > 0,  NULLIF(DESC_GATE_STATUS08, ''), NULL),
            IF(FIND_IN_SET('12', vExpEvt) > 0, NULLIF(DESC_GATE_STATUS12, ''), NULL)
           ) INTO EVT_DESC
      FROM TB_DATA_RCV_ANAL
     WHERE ANAL_ID = iAnlzID 
       AND DTL_IP = vGateIP
     LIMIT 1;

    RETURN TRIM(EVT_DESC);

END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_uca1400_ai_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_DescEventAt`(`iAnlzID` INT,
	`vGateIP` VARCHAR(50),
	`vExpEvt` VARCHAR(50),
	`iAnlzDate` VARCHAR(20)
) RETURNS text CHARSET utf8mb4 COLLATE utf8mb4_general_ci
    SQL SECURITY INVOKER
    COMMENT 'Event 설명 append (일시 지정: 월 파티션 프루닝)'
BEGIN

DECLARE EVT_DESC TEXT;

    SELECT CONCAT_WS(', ',
            IF(FIND_IN_SET('1', vExpEvt) > 0,  NULLIF(DESC_GATE_STATUS01, ''), NULL),
            IF(FIND_IN_SET('2', vExpEvt) > 0,  NULLIF(DESC_GATE_STATUS02, ''), NULL),
            IF(FIND_IN_SET('3', vExpEvt) > 0,  NULLIF(DESC_GATE_STATUS03, ''), NULL),
            IF(FIND_IN_SET('4', vExpEvt) > 0,  NULLIF(DESC_GATE_STATUS04, ''), NULL),
            IF(FIND_IN_SET('5', vExpEvt) > 0,  NULLIF(DESC_GATE_STATUS05, ''), NULL),
            IF(FIND_IN_SET('6', vExpEvt) > 0,  NULLIF(DESC_GATE_STATUS06, ''), NULL),
            IF(FIND_IN_SET('7', vExpEvt) > 0,  NULLIF(DESC_GATE_STATUS07, ''), NULL),
            IF(FIND_IN_SET('8', vExpEvt) > 0,  NULLIF(DESC_GATE_STATUS08, ''), NULL),
            IF(FIND_IN_SET('12', vExpEvt) > 0, NULLIF(DESC_GATE_STATUS12, ''), NULL)
           ) INTO EVT_DESC
      FROM TB_DATA_RCV_ANAL
     WHERE ANAL_ID = iAnlzID
       AND ANAL_DATE = iAnlzDate 
       AND DTL_IP = vGateIP
     LIMIT 1;

    RETURN TRIM(EVT_DESC);

END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_DescSnd`(`iSndID` INT,
	`sGateIP` VARCHAR(20)
) RETURNS text CHARSET utf8mb4 COLLATE utf8mb4_general_ci
    SQL SECURITY INVOKER
    COMMENT '전송 Control Data'
BEGIN

DECLARE SEND_DESC TEXT;
    
    
    SELECT CONCAT_WS(', ',
            
            CASE CONV(SUBSTR(CleanData, 3, 2), 16, 10)
                WHEN 1 THEN 'IN(CARD)/OUT(CARD)'
                WHEN 2 THEN 'IN(CARD)/OUT(FREE)'
                WHEN 3 THEN 'IN(FREE)/OUT(CARD)'
                WHEN 4 THEN 'IN(FREE)/OUT(FREE)'
                WHEN 5 THEN 'OPEN(REMOTE)'
                WHEN 6 THEN 'CLOSED(REMOTE)'
                WHEN 7 THEN 'IN(CARD)/OUT(CLOSED)'
                WHEN 8 THEN 'IN(CLOSED)/OUT(CARD)'
                WHEN 9 THEN 'IN(FREE)/OUT(CLOSED)'
                WHEN 10 THEN 'IN(CLOSED)/OUT(FREE)'
                WHEN 21 THEN 'REVERSE OPEN(FLAP GATE)'
                ELSE NULL END,
            
            
            CASE CONV(SUBSTR(CleanData, 5, 2), 16, 10)
                WHEN 1 THEN 'LOW MODE'
                WHEN 2 THEN 'MIDDLE MODE'
                WHEN 3 THEN 'HIGH MODE'
                WHEN 4 THEN 'HIGHHIGH MODE'
                ELSE NULL END,
            
            
            CASE WHEN CONV(SUBSTR(CleanData, 41, 2), 16, 10) = 1 THEN 'POWER/SENSOR RESET' ELSE NULL END,
            
            
            CASE WHEN CONV(SUBSTR(CleanData, 43, 2), 16, 10) = 1 THEN 'MAIN BOARD RESET' ELSE NULL END,

            
            CASE WHEN CONV(SUBSTR(CleanData, 45, 2), 16, 10) = 1 
                  AND CONV(SUBSTR(CleanData, 47, 2), 16, 10) = 1 THEN 'MOTOR RESET' ELSE NULL END
           ) INTO SEND_DESC
      FROM (
          SELECT REPLACE(SND_DATA, '-', '') AS CleanData
            FROM TB_DATA_SND
           WHERE SND_ID = iSndID 
             AND DTL_IP = sGateIP
           LIMIT 1
      ) A;

    RETURN TRIM(SEND_DESC);

END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_GateName`(`inDtlIP` VARCHAR(50),
	`inDtlNo` INT,
	`inDtlLaneNo` INT
) RETURNS text CHARSET utf8mb4 COLLATE utf8mb4_general_ci
    SQL SECURITY INVOKER
    COMMENT '게이트 설치장소, 그룹, 레인 번호 조회'
BEGIN

DECLARE gate_nm TEXT;
    
	SELECT CONCAT(c.loc_nm, ' ', b.grp_nm, '( ', a.dtl_nm, ' )') INTO gate_nm
	  FROM tb_gate_dtl a 
	 INNER JOIN tb_gate_grp b ON b.loc_id = a.loc_id AND b.grp_id = a.grp_id AND b.use_yn = a.use_yn
	 INNER JOIN tb_gate_loc c ON c.loc_id = a.loc_id AND c.use_yn = a.use_yn
	 WHERE a.use_yn = 'Y'
	   AND a.dtl_ip = inDtlIP
	   AND a.dtl_no = inDtlNo
	   AND a.dtl_lane_no = inDtlLaneNo
	 LIMIT 1; 
	
	RETURN TRIM(gate_nm);
    
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_GateNameTree`(`inDtlIP` VARCHAR(50),
	`inDtlNo` INT,
	`inDtlLaneNo` INT
) RETURNS text CHARSET utf8mb4 COLLATE utf8mb4_general_ci
    SQL SECURITY INVOKER
    COMMENT 'Gate Full Name'
BEGIN

	DECLARE gate_nm TEXT;

	SELECT CONCAT(c.loc_nm, b.grp_nm, a.dtl_nm) INTO gate_nm
	  FROM tb_gate_dtl a 
	 INNER JOIN tb_gate_grp b ON b.loc_id = a.loc_id AND b.grp_id = a.grp_id AND b.use_yn = a.use_yn
	 INNER JOIN tb_gate_loc c ON c.loc_id = a.loc_id AND c.use_yn = a.use_yn
	 WHERE a.use_yn = 'Y'
	   AND a.dtl_ip = inDtlIP
	   AND a.dtl_no = inDtlNo
	   AND a.dtl_lane_no = inDtlLaneNo
	 LIMIT 1; 
	
	RETURN TRIM(gate_nm);

END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_GateNm`(`iID` INT,
	`sGubun` CHAR(3)
) RETURNS text CHARSET utf8mb4 COLLATE utf8mb4_general_ci
    SQL SECURITY INVOKER
    COMMENT '장소명 조회'
BEGIN

    DECLARE sRetNm   TEXT;
    
    DECLARE sGubunUp CHAR(3);
    SET sGubunUp = UPPER(sGubun);

    IF sGubunUp = 'PLC' THEN
        SELECT loc_nm INTO sRetNm
          FROM tb_gate_loc
         WHERE loc_id = iID
           AND use_yn = 'Y'
         LIMIT 1;

    ELSEIF sGubunUp = 'GRP' THEN
        SELECT grp_nm INTO sRetNm
          FROM tb_gate_grp
         WHERE grp_id = iID
           AND use_yn = 'Y'
         LIMIT 1;

    ELSEIF sGubunUp = 'DTL' THEN
        SELECT dtl_nm INTO sRetNm
          FROM tb_gate_dtl
         WHERE dtl_id = iID
           AND use_yn = 'Y'
         LIMIT 1;
    END IF;

    RETURN TRIM(sRetNm);

END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_get_code_name`(vCodeGrp VARCHAR(5),
    vCodeCd VARCHAR(10)
) RETURNS varchar(50) CHARSET utf8mb4 COLLATE utf8mb4_general_ci
    READS SQL DATA
    DETERMINISTIC
BEGIN
    DECLARE vCodeNm VARCHAR(50);
    SELECT code_nm INTO vCodeNm
    FROM tb_code
    WHERE code_grp = vCodeGrp AND code_cd = vCodeCd AND use_yn = 1
    LIMIT 1;
    RETURN IFNULL(vCodeNm, vCodeCd);
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_get_gate_status`(vStatusCode TINYINT UNSIGNED, vStatusType VARCHAR(5)) RETURNS varchar(50) CHARSET utf8mb4 COLLATE utf8mb4_general_ci
    DETERMINISTIC
BEGIN
    RETURN CASE vStatusType
        WHEN 'GST01' THEN IF(vStatusCode = 1, 'BACK RUSH(역방향 진입) 발생', '')
        WHEN 'GST02' THEN IF(vStatusCode = 1, 'TAIL GATING(뒤따름) 발생', '')
        WHEN 'GST03' THEN IF(vStatusCode = 1, 'WAITING(진입 후 장시간 대기) 발생', '')
        WHEN 'GST04' THEN IF(vStatusCode = 1, 'ANTI-PASS(인증 진입 후 되돌아나옴) 발생', '')
        WHEN 'GST05' THEN IF(vStatusCode = 1, 'OPEN/CLOSE', '')
        WHEN 'GST06' THEN IF(vStatusCode = 1, 'REMOCON OPEN/CLOSE', '')
        WHEN 'GST07' THEN IF(vStatusCode = 1, 'FIRE ALARM', '')
        WHEN 'GST08' THEN IF(vStatusCode = 1, 'AC POWER RESET', '')
        WHEN 'GST09' THEN IF(vStatusCode = 3, 'SUB BOARD COMMUNICATION ERROR', '')
        WHEN 'GST10' THEN IF(vStatusCode = 3, 'MAIN MOTOR ERROR', '')
        WHEN 'GST11' THEN IF(vStatusCode = 3, 'SUB MOTOR ERROR', '')
        WHEN 'GST12' THEN IF(vStatusCode = 1, 'EMERGENCY', '')
        ELSE ''
    END;
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_get_gate_type`(vTypeCode TINYINT UNSIGNED) RETURNS varchar(50) CHARSET utf8mb4 COLLATE utf8mb4_general_ci
    DETERMINISTIC
BEGIN
    RETURN IFNULL(ELT(vTypeCode, 'SR-1400', 'Flap', 'Turn', 'Fast'), CAST(vTypeCode AS CHAR));
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_get_security_mode`(vSecCode TINYINT UNSIGNED) RETURNS varchar(20) CHARSET utf8mb4 COLLATE utf8mb4_general_ci
    DETERMINISTIC
BEGIN
    RETURN IFNULL(ELT(vSecCode, 'LOW MODE', 'MIDDLE MODE', 'HIGH MODE', 'HIGHHIGH MODE'), CAST(vSecCode AS CHAR));
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_get_sensor_error`(vSensorCode TINYINT UNSIGNED, vSensorNo VARCHAR(3)) RETURNS varchar(20) CHARSET utf8mb4 COLLATE utf8mb4_general_ci
    DETERMINISTIC
BEGIN
    RETURN IF(vSensorCode = 3, vSensorNo, '');
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_get_user_mode`(vModeCode TINYINT UNSIGNED) RETURNS varchar(30) CHARSET utf8mb4 COLLATE utf8mb4_general_ci
    DETERMINISTIC
BEGIN
    
    RETURN CASE vModeCode
        WHEN 1 THEN 'IN(CARD)/OUT(CARD)'
        WHEN 2 THEN 'IN(CARD)/OUT(FREE)'
        WHEN 3 THEN 'IN(FREE)/OUT(CARD)'
        WHEN 4 THEN 'IN(FREE)/OUT(FREE)'
        WHEN 5 THEN 'OPEN'
        WHEN 6 THEN 'CLOSED'
        WHEN 7 THEN 'IN(CARD)/OUT(CLOSED)'
        WHEN 8 THEN 'IN(CLOSED)/OUT(CARD)'
        WHEN 9 THEN 'IN(FREE)/OUT(CLOSED)'
        WHEN 10 THEN 'IN(CLOSED)/OUT(FREE)'
        WHEN 21 THEN 'REVERSE OPEN'
        ELSE CAST(vModeCode AS CHAR)
    END;
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_LaneCnt`(`iPlcId` INT,
	`iGrpId` INT
) RETURNS int(11)
    SQL SECURITY INVOKER
    COMMENT '그룹별 레인 수 반환'
BEGIN

DECLARE iLaneCnt INT;

SELECT lane_cnt into iLaneCnt
  FROM tb_gate_grp
 WHERE 1=1
   AND use_yn = 'Y'
   AND loc_id = iPlcId
   AND grp_id = iGrpId
 LIMIT 1;

RETURN iLaneCnt;

END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_NetStateChk`(`gbnType` VARCHAR(3),
	`gbnId` INT,
	`laneCnt` INT
) RETURNS int(11)
    SQL SECURITY INVOKER
    COMMENT '게이트 네트워크 상태 반환'
BEGIN

DECLARE checkCnt INT;

SET checkCnt = 0;

SELECT COUNT(*) INTO checkCnt FROM DUAL;

RETURN checkCnt;

END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_PastDoorCnt`(`sDate` VARCHAR(20),
	`iPlcID` INT,
	`iGrpID` INT,
	`iLaneNo` INT,
	`sGateIP` VARCHAR(20)
) RETURNS int(11)
    SQL SECURITY INVOKER
    COMMENT '전일 누적 Master IN Count'
BEGIN

	DECLARE dTargetDate DATETIME;    
	DECLARE dYesterday DATETIME;     
	DECLARE dMinDate DATETIME;       
	DECLARE iTotCnt INT DEFAULT 0;
	
	
	SET dTargetDate = STR_TO_DATE(sDate, '%Y%m%d%H%i');
	SET dYesterday = DATE_SUB(dTargetDate, INTERVAL 1 DAY);
	
	
	SELECT MAX(opr_date) INTO dMinDate
	  FROM tb_opr_status
	 WHERE use_yn = 'Y'
	   AND opr_door_total = 0 
	   AND loc_id = iPlcID
	   AND grp_id = iGrpID
	   AND dtl_lane_no = iLaneNo
	   AND dtl_ip = sGateIP;
	
	
	
	IF dMinDate IS NOT NULL AND dYesterday > dMinDate THEN
		
		SELECT MAX(IFNULL(opr_door_total, 0)) INTO iTotCnt
		  FROM tb_opr_status
		 WHERE use_yn = 'Y'
		   AND loc_id = iPlcID
		   AND grp_id = iGrpID
		   AND dtl_lane_no = iLaneNo
		   AND dtl_ip = sGateIP
		   
		   AND opr_date >= DATE_FORMAT(dYesterday, '%Y%m%d%H%i') 
		   AND opr_date <= CONCAT(DATE_FORMAT(dYesterday, '%Y%m%d'), '2359');
	ELSE
		
		IF dMinDate IS NOT NULL THEN
		   SELECT MAX(IFNULL(opr_door_total, 0)) INTO iTotCnt
		     FROM tb_opr_status
		    WHERE use_yn = 'Y'
		      AND loc_id = iPlcID
		      AND grp_id = iGrpID
		      AND dtl_lane_no = iLaneNo
		      AND dtl_ip = sGateIP
		      AND opr_date >= DATE_FORMAT(dMinDate, '%Y%m%d%H%i')
		      AND opr_date <= CONCAT(DATE_FORMAT(dMinDate, '%Y%m%d'), '2359');
		ELSE
		   SET iTotCnt = 0;
		END IF;
	END IF;
	
	RETURN IF(iTotCnt < 0, 0, iTotCnt);
	
 
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_PastInCnt`(`sDate` VARCHAR(20),
	`iPlcID` INT,
	`iGrpID` INT,
	`iLaneNo` INT,
	`sGateIP` VARCHAR(20)
) RETURNS int(11)
    SQL SECURITY INVOKER
    COMMENT '전일 누적 Master IN Count'
BEGIN

	DECLARE dTargetDate DATETIME;    
	DECLARE dYesterday DATETIME;     
	DECLARE dMinDate DATETIME;       
	DECLARE iTotCnt INT DEFAULT 0;
	
	
	SET dTargetDate = STR_TO_DATE(sDate, '%Y%m%d%H%i');
	SET dYesterday = DATE_SUB(dTargetDate, INTERVAL 1 DAY);
	
	
	SELECT MAX(opr_date) INTO dMinDate
	  FROM tb_opr_status
	 WHERE use_yn = 'Y'
	   AND opr_in_total = 0 
	   AND loc_id = iPlcID
	   AND grp_id = iGrpID
	   AND dtl_lane_no = iLaneNo
	   AND dtl_ip = sGateIP;
	
	
	
	IF dMinDate IS NOT NULL AND dYesterday > dMinDate THEN
		
		SELECT MAX(IFNULL(opr_in_total, 0)) INTO iTotCnt
		  FROM tb_opr_status
		 WHERE use_yn = 'Y'
		   AND loc_id = iPlcID
		   AND grp_id = iGrpID
		   AND dtl_lane_no = iLaneNo
		   AND dtl_ip = sGateIP
		   
		   AND opr_date >= DATE_FORMAT(dYesterday, '%Y%m%d%H%i') 
		   AND opr_date <= CONCAT(DATE_FORMAT(dYesterday, '%Y%m%d'), '2359');
	ELSE
		
		IF dMinDate IS NOT NULL THEN
		   SELECT MAX(IFNULL(opr_in_total, 0)) INTO iTotCnt
		     FROM tb_opr_status
		    WHERE use_yn = 'Y'
		      AND loc_id = iPlcID
		      AND grp_id = iGrpID
		      AND dtl_lane_no = iLaneNo
		      AND dtl_ip = sGateIP
		      AND opr_date >= DATE_FORMAT(dMinDate, '%Y%m%d%H%i')
		      AND opr_date <= CONCAT(DATE_FORMAT(dMinDate, '%Y%m%d'), '2359');
		ELSE
		   SET iTotCnt = 0;
		END IF;
	END IF;
	
	RETURN IF(iTotCnt < 0, 0, iTotCnt);
	
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_PastTotCnt`(`sDate` VARCHAR(20),
	`iPlcID` INT,
	`iGrpID` INT,
	`iLaneNo` INT,
	`sGateIP` VARCHAR(20)
) RETURNS int(11)
    SQL SECURITY INVOKER
    COMMENT '전일 누적 Count 조회 반환'
BEGIN

	DECLARE dTargetDate DATETIME;    
	DECLARE dYesterday DATETIME;     
	DECLARE dMinDate DATETIME;       
	DECLARE iTotCnt INT DEFAULT 0;
	
	
	SET dTargetDate = STR_TO_DATE(sDate, '%Y%m%d%H%i');
	SET dYesterday = DATE_SUB(dTargetDate, INTERVAL 1 DAY);
	
	
	SELECT MAX(opr_date) INTO dMinDate
	  FROM tb_opr_status
	 WHERE use_yn = 'Y'
	   AND opr_total_count = 0 
	   AND loc_id = iPlcID
	   AND grp_id = iGrpID
	   AND dtl_lane_no = iLaneNo
	   AND dtl_ip = sGateIP;
	
	
	
	IF dMinDate IS NOT NULL AND dYesterday > dMinDate THEN
		
		SELECT MAX(IFNULL(opr_total_count, 0)) INTO iTotCnt
		  FROM tb_opr_status
		 WHERE use_yn = 'Y'
		   AND loc_id = iPlcID
		   AND grp_id = iGrpID
		   AND dtl_lane_no = iLaneNo
		   AND dtl_ip = sGateIP
		   
		   AND opr_date >= DATE_FORMAT(dYesterday, '%Y%m%d%H%i') 
		   AND opr_date <= CONCAT(DATE_FORMAT(dYesterday, '%Y%m%d'), '2359');
	ELSE
		
		IF dMinDate IS NOT NULL THEN
		   SELECT MAX(IFNULL(opr_total_count, 0)) INTO iTotCnt
		     FROM tb_opr_status
		    WHERE use_yn = 'Y'
		      AND loc_id = iPlcID
		      AND grp_id = iGrpID
		      AND dtl_lane_no = iLaneNo
		      AND dtl_ip = sGateIP
		      AND opr_date >= DATE_FORMAT(dMinDate, '%Y%m%d%H%i')
		      AND opr_date <= CONCAT(DATE_FORMAT(dMinDate, '%Y%m%d'), '2359');
		ELSE
		   SET iTotCnt = 0;
		END IF;
	END IF;
	
	RETURN IF(iTotCnt < 0, 0, iTotCnt);
	
 
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufnc_PlcNm`(`iPlcID` INT,
	`iGrpID` INT,
	`sGateIP` VARCHAR(20),
	`iLaneNo` INT,
	`sGubun` CHAR(3)
) RETURNS text CHARSET utf8mb4 COLLATE utf8mb4_general_ci
    SQL SECURITY INVOKER
    COMMENT '설치 장소명 조회'
BEGIN

    DECLARE sRetNm   TEXT;
    
    DECLARE sGubunUp CHAR(3);
    SET sGubunUp = UPPER(sGubun);

    IF sGubunUp = 'PLC' THEN
        
        SELECT c.loc_nm INTO sRetNm
          FROM tb_gate_loc c
         WHERE c.loc_id = iPlcID
           AND c.use_yn = 'Y'
         LIMIT 1;

    ELSEIF sGubunUp = 'GRP' THEN
        
        SELECT CONCAT(c.loc_nm, ' ', b.grp_nm) INTO sRetNm
          FROM tb_gate_grp b
         INNER JOIN tb_gate_loc c
            ON c.loc_id = b.loc_id
           AND c.use_yn = 'Y'
         WHERE b.grp_id  = iGrpID
           AND b.loc_id  = iPlcID
           AND b.use_yn  = 'Y'
         LIMIT 1;

    ELSEIF sGubunUp = 'DTL' THEN
        
        SELECT CONCAT(c.loc_nm, ' ', a.dtl_nm) INTO sRetNm
          FROM tb_gate_dtl a
         INNER JOIN tb_gate_grp b
            ON b.grp_id  = a.grp_id
           AND b.loc_id  = a.loc_id
           AND b.use_yn  = 'Y'
         INNER JOIN tb_gate_loc c
            ON c.loc_id  = a.loc_id
           AND c.use_yn  = 'Y'
         WHERE a.dtl_ip      = sGateIP
           AND a.dtl_lane_no = iLaneNo
           AND a.grp_id      = iGrpID
           AND a.loc_id      = iPlcID
           AND a.use_yn      = 'Y'
         LIMIT 1;

    END IF;

    RETURN TRIM(sRetNm);


END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'STRICT_TRANS_TABLES,ERROR_FOR_DIVISION_BY_ZERO,NO_AUTO_CREATE_USER,NO_ENGINE_SUBSTITUTION' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_uca1400_ai_ci */ ;
DELIMITER ;;
CREATE FUNCTION IF NOT EXISTS `ufn_part_month`(pBase DATE, pAddMonths INT) RETURNS char(6) CHARSET utf8mb4 COLLATE utf8mb4_general_ci
    DETERMINISTIC
    SQL SECURITY INVOKER
BEGIN
    RETURN DATE_FORMAT(DATE_ADD(DATE_FORMAT(pBase, '%Y-%m-01'), INTERVAL pAddMonths MONTH), '%Y%m');
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE PROCEDURE IF NOT EXISTS `usp_backup_anlz_del`(
	IN `sFrDate` VARCHAR(20),
	IN `sToDate` VARCHAR(20)
)
    SQL SECURITY INVOKER
    COMMENT '백업된 분석 데이터를 삭제'
BEGIN

    START TRANSACTION;

    
    DELETE FROM securance_gate.tb_data_rcv_anal
     WHERE 1 = 1
       AND 0 < LENGTH(TRIM(anal_tp))
       AND anal_date >= sFrDate
       AND anal_date <= sToDate;

    COMMIT;

    OPTIMIZE TABLE securance_gate.tb_data_rcv_anal;

END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE PROCEDURE IF NOT EXISTS `usp_backup_raw_del`(
	IN `sFrDate` VARCHAR(20),
	IN `sToDate` VARCHAR(20)
)
    SQL SECURITY INVOKER
    COMMENT '백업된 데이터를 삭제'
BEGIN

    START TRANSACTION;

    
    DELETE FROM securance_gate.tb_data_rcv
     WHERE 1 = 1
       AND rcv_date >= sFrDate
       AND rcv_date <= sToDate;

    COMMIT;

    OPTIMIZE TABLE securance_gate.tb_data_rcv;

END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE PROCEDURE IF NOT EXISTS `usp_backup_rcv_anlz`(
	IN `sTableNm` VARCHAR(20),
	IN `sFrDate` VARCHAR(20),
	IN `sToDate` VARCHAR(20)
)
    SQL SECURITY INVOKER
    COMMENT '분석 Data 월 단위 백업'
BEGIN

    
    
    IF sTableNm NOT REGEXP '^[a-zA-Z0-9_]+$' THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'usp_backup_rcv_anlz: 유효하지 않은 테이블명입니다.';
    END IF;

    
    IF sFrDate NOT REGEXP '^[0-9]{8,14}$' OR sToDate NOT REGEXP '^[0-9]{8,14}$' THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'usp_backup_rcv_anlz: 유효하지 않은 날짜 형식입니다.';
    END IF;

    START TRANSACTION;

    
    SET @sql = CONCAT(
        'CREATE TABLE securance_gate.', sTableNm,
        ' SELECT * FROM securance_gate.tb_data_rcv_anal',
        ' WHERE 1=1',
        ' AND 0 < LENGTH(TRIM(anal_tp))',
        ' AND anal_date >= ''', sFrDate, '''',
        ' AND anal_date <= ''', sToDate, ''''
    );
    PREPARE vSQL FROM @sql;
    EXECUTE vSQL;
    DEALLOCATE PREPARE vSQL;

    COMMIT;

END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE PROCEDURE IF NOT EXISTS `usp_backup_rcv_raw`(
	IN `sTableNm` VARCHAR(20),
	IN `sFrDate` VARCHAR(20),
	IN `sToDate` VARCHAR(20)
)
    SQL SECURITY INVOKER
    COMMENT '수신된 RAW Data 월별 백업'
BEGIN

    
    IF sTableNm NOT REGEXP '^[a-zA-Z0-9_]+$' THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'usp_backup_rcv_raw: 유효하지 않은 테이블명입니다.';
    END IF;

    
    IF sFrDate NOT REGEXP '^[0-9]{8,14}$' OR sToDate NOT REGEXP '^[0-9]{8,14}$' THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'usp_backup_rcv_raw: 유효하지 않은 날짜 형식입니다.';
    END IF;

    START TRANSACTION;

    SET @sql = CONCAT(
        'CREATE TABLE securance_gate.', sTableNm,
        ' SELECT * FROM securance_gate.tb_data_rcv',
        ' WHERE 1=1',
        ' AND rcv_date >= ''', sFrDate, '''',
        ' AND rcv_date <= ''', sToDate, ''''
    );
    PREPARE vSQL FROM @sql;
    EXECUTE vSQL;
    DEALLOCATE PREPARE vSQL;

    COMMIT;

END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE PROCEDURE IF NOT EXISTS `usp_get_analysis_stats`(
	IN `vStartDate` VARCHAR(8),
	IN `vEndDate` VARCHAR(8)
)
    SQL SECURITY INVOKER
BEGIN
    SELECT
        LEFT(a.anal_date, 8) AS date,
        at.code_nm AS anal_type,
        COUNT(*) AS total_count,
        SUM(CASE WHEN a.err_type = 3 THEN 1 ELSE 0 END) AS error_count,
        SUM(CASE WHEN a.resolve_yn = 'Y' THEN 1 ELSE 0 END) AS resolved_count,
        SUM(CASE WHEN a.has_status_event = 1 THEN 1 ELSE 0 END) AS status_event_count,
        SUM(CASE WHEN a.has_error_event = 1 THEN 1 ELSE 0 END) AS error_event_count
    FROM tb_data_rcv_anal a
    LEFT JOIN tb_code at ON at.code_grp = 'ATYPE' AND at.code_cd = a.anal_tp
    WHERE LEFT(a.anal_date, 8) BETWEEN vStartDate AND vEndDate
    GROUP BY LEFT(a.anal_date, 8), a.anal_tp, at.code_nm
    ORDER BY date DESC, anal_type;

    SELECT
        a.dtl_ip,
        a.dtl_lane_no,
        g.code_nm AS gate_type,
        COUNT(*) AS total_count,
        SUM(CASE WHEN a.err_type = 3 THEN 1 ELSE 0 END) AS error_count,
        ROUND(AVG(CASE WHEN a.err_type = 3 THEN 1 ELSE 0 END) * 100, 2) AS error_rate
    FROM tb_data_rcv_anal a
    LEFT JOIN tb_code g ON g.code_grp = 'GATE' AND g.code_cd = a.dtl_type_cd
    WHERE LEFT(a.anal_date, 8) BETWEEN vStartDate AND vEndDate
    GROUP BY a.dtl_ip, a.dtl_lane_no, a.dtl_type_cd, g.code_nm
    HAVING error_count > 0
    ORDER BY error_rate DESC, total_count DESC;
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE PROCEDURE IF NOT EXISTS `usp_get_code_list`(
	IN `vCodeGrp` VARCHAR(5)
)
    SQL SECURITY INVOKER
BEGIN
    SELECT
        code_grp,
        code_cd,
        code_nm,
        code_desc,
        disp_order,
        use_yn
    FROM tb_code
    WHERE code_grp = vCodeGrp
      AND use_yn = 1
    ORDER BY disp_order, code_cd;
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE PROCEDURE IF NOT EXISTS `usp_manage_code`(
	IN `vCodeGrp` VARCHAR(5),
	IN `vCodeCd` VARCHAR(10),
	IN `vCodeNm` VARCHAR(50),
	IN `vCodeDesc` VARCHAR(100),
	IN `vDispOrder` TINYINT,
	IN `vUseYn` VARCHAR(1),
	IN `vRegUser` VARCHAR(20)
)
    SQL SECURITY INVOKER
BEGIN
    
    INSERT INTO tb_code (
        code_grp, code_cd, code_nm, code_desc,
        disp_order, use_yn, reg_user, mod_user
    ) VALUES (
        vCodeGrp, vCodeCd, vCodeNm, vCodeDesc,
        vDispOrder, IF(vUseYn = 'Y', 1, 0), vRegUser, vRegUser
    )
    ON DUPLICATE KEY UPDATE
        code_nm = vCodeNm,
        code_desc = vCodeDesc,
        disp_order = vDispOrder,
        use_yn = IF(vUseYn = 'Y', 1, 0),
        mod_user = vRegUser,
        mod_date = CURRENT_TIMESTAMP();

    SELECT ROW_COUNT() AS affected_rows;
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'IGNORE_SPACE,STRICT_TRANS_TABLES,ERROR_FOR_DIVISION_BY_ZERO,NO_AUTO_CREATE_USER,NO_ENGINE_SUBSTITUTION' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE PROCEDURE IF NOT EXISTS `usp_net_check_data`(
    IN vSvrIP VARCHAR(20),
    IN vDtlIP VARCHAR(20),
    IN vRcvData MEDIUMTEXT,
    IN vState VARCHAR(1)
)
    SQL SECURITY INVOKER
BEGIN
    DECLARE vDtlNo   INT UNSIGNED DEFAULT 1;
    DECLARE vLaneNo  TINYINT UNSIGNED DEFAULT 1;
    DECLARE vDtlId   BIGINT UNSIGNED DEFAULT 0;
    DECLARE vDtlType INT DEFAULT 1;
    DECLARE vLocId   BIGINT UNSIGNED DEFAULT 0;
    DECLARE vGrpId   BIGINT UNSIGNED DEFAULT 0;
    DECLARE vCheckTime VARCHAR(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vServerCd VARCHAR(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci DEFAULT 'SERVER';

    DECLARE vSeq     BIGINT UNSIGNED;
    DECLARE done     INT DEFAULT 0;

    DECLARE cur CURSOR FOR
        SELECT a.dtl_no, a.dtl_lane_no, a.dtl_id, a.dtl_type, a.loc_id, a.grp_id
          FROM tb_gate_dtl a
         INNER JOIN tb_gate_loc b ON a.loc_id = b.loc_id AND b.use_yn = 'Y'
         INNER JOIN tb_gate_grp c ON a.loc_id = c.loc_id AND a.grp_id = c.grp_id AND c.use_yn = 'Y'
         WHERE a.use_yn = 'Y'
           AND a.dtl_ip = vDtlIP;

    DECLARE CONTINUE HANDLER FOR NOT FOUND SET done = 1;

    SET vCheckTime = DATE_FORMAT(NOW(), '%Y%m%d%H%i%s');

    START TRANSACTION;

    OPEN cur;
    lane_loop: LOOP
        FETCH cur INTO vDtlNo, vLaneNo, vDtlId, vDtlType, vLocId, vGrpId;
        IF done THEN LEAVE lane_loop; END IF;

        SET vSeq = NEXT VALUE FOR tb_net_state_seq;

        INSERT INTO tb_net_state
            (dtl_ip, dtl_no, dtl_lane_no, dtl_state, dtl_id, dtl_type, loc_id, grp_id,
             snd_raw, check_time, server_ip, server_cd, applied_seq, reg_date, mod_date)
        VALUES
            (vDtlIP, vDtlNo, vLaneNo, vState, vDtlId, vDtlType, vLocId, vGrpId,
             vRcvData, vCheckTime, vSvrIP, vServerCd, vSeq, NOW(), NOW())
        ON DUPLICATE KEY UPDATE

            dtl_state   = IF(applied_seq <= vSeq, vState, dtl_state),
            dtl_type    = IF(applied_seq <= vSeq, vDtlType, dtl_type),
            snd_raw     = IF(applied_seq <= vSeq, vRcvData, snd_raw),
            server_ip   = IF(applied_seq <= vSeq, vSvrIP, server_ip),
            server_cd   = IF(applied_seq <= vSeq, vServerCd, server_cd),
            check_time  = IF(applied_seq <= vSeq, vCheckTime, check_time),
            mod_date    = IF(applied_seq <= vSeq, NOW(), mod_date),
            applied_seq = IF(applied_seq <= vSeq, vSeq, applied_seq);
    END LOOP;
    CLOSE cur;

    COMMIT;
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'STRICT_TRANS_TABLES,ERROR_FOR_DIVISION_BY_ZERO,NO_AUTO_CREATE_USER,NO_ENGINE_SUBSTITUTION' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_uca1400_ai_ci */ ;
DELIMITER ;;
CREATE PROCEDURE IF NOT EXISTS `usp_partition_check`(IN pMinAheadMonths INT)
    SQL SECURITY INVOKER
BEGIN
    DECLARE vNeed CHAR(6);
    SET vNeed = ufn_part_month(CURDATE(), pMinAheadMonths);

    SELECT CAST('event_scheduler' AS CHAR CHARACTER SET utf8mb4) AS item,
           CAST(@@global.event_scheduler AS CHAR CHARACTER SET utf8mb4) AS value,
           CAST(IF(@@global.event_scheduler = 'ON', 'OK', 'WARN: 꺼져 있으면 파티션이 자동 추가되지 않음(my.ini 에 event_scheduler=ON)') AS CHAR CHARACTER SET utf8mb4) AS status
    UNION ALL
    SELECT 'ev_partition_maintain', IFNULL(MAX(STATUS), '없음'),
           IF(MAX(STATUS) = 'ENABLED', 'OK', 'WARN: 이벤트가 없거나 비활성')
      FROM information_schema.EVENTS
     WHERE EVENT_SCHEMA = DATABASE() AND EVENT_NAME = 'ev_partition_maintain'
    UNION ALL
    SELECT t.tbl, IFNULL(p.last_p, '-'),
           IF(p.last_p >= vNeed, 'OK',
              IF(IFNULL(p.cnt, 0) = 0, 'WARN: 파티션 테이블이 아님', CONCAT('WARN: 마지막 월 파티션이 ', vNeed, ' 미만')))
      FROM (SELECT 'tb_data_rcv' AS tbl UNION ALL SELECT 'tb_data_rcv_anal'
            UNION ALL SELECT 'tb_data_rcv_log' UNION ALL SELECT 'tb_data_rcv_state') t
      LEFT JOIN (SELECT TABLE_NAME,
                        MAX(IF(PARTITION_NAME REGEXP '^p[0-9]{6}$', SUBSTR(PARTITION_NAME, 2), NULL)) AS last_p,
                        COUNT(PARTITION_NAME) AS cnt
                   FROM information_schema.PARTITIONS
                  WHERE TABLE_SCHEMA = DATABASE()
                  GROUP BY TABLE_NAME) p ON p.TABLE_NAME = t.tbl
    UNION ALL
    SELECT 'maint_log FAIL(최근 7일)', CAST(COUNT(*) AS CHAR),
           IF(COUNT(*) = 0, 'OK', 'WARN: SELECT * FROM tb_partition_maint_log ORDER BY log_id DESC; 로 원인 확인')
      FROM tb_partition_maint_log
     WHERE result = 'FAIL' AND log_time >= NOW() - INTERVAL 7 DAY;
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'STRICT_TRANS_TABLES,ERROR_FOR_DIVISION_BY_ZERO,NO_AUTO_CREATE_USER,NO_ENGINE_SUBSTITUTION' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_uca1400_ai_ci */ ;
DELIMITER ;;
CREATE PROCEDURE IF NOT EXISTS `usp_partition_init`(IN pTable VARCHAR(64), IN pPkCol VARCHAR(64), IN pDateCol VARCHAR(64),
                                    IN pAheadMonths INT, IN pMaxBackMonths INT)
    SQL SECURITY INVOKER
BEGIN
    DECLARE vParted INT DEFAULT 0;
    DECLARE vCurMon DATE DEFAULT DATE_FORMAT(CURDATE(), '%Y-%m-01');
    DECLARE vMinDt DATE;
    DECLARE vMin CHAR(6);
    DECLARE vMonths INT;
    DECLARE vI INT DEFAULT 0;
    DECLARE vList TEXT;

    
    IF pTable NOT REGEXP '^[A-Za-z0-9_]+$' OR pPkCol NOT REGEXP '^[A-Za-z0-9_]+$' OR pDateCol NOT REGEXP '^[A-Za-z0-9_]+$' THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '테이블/컬럼 이름 형식이 올바르지 않습니다';
    END IF;
    IF (SELECT COUNT(DISTINCT COLUMN_NAME) FROM information_schema.COLUMNS
         WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = pTable AND COLUMN_NAME IN (pPkCol, pDateCol)) < 2 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '현재 DB에 해당 테이블/컬럼이 없습니다';
    END IF;

    SELECT COUNT(*) INTO vParted FROM information_schema.PARTITIONS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = pTable AND PARTITION_NAME IS NOT NULL;
    IF vParted > 0 THEN
        SELECT CONCAT(pTable, ': 이미 파티션됨 - 건너뜀') AS msg;
    ELSE
        
        SET @q = CONCAT('SELECT MIN(LEFT(`', pDateCol, '`,6)) INTO @vMin FROM `', pTable,
                        '` WHERE `', pDateCol, '` REGEXP ''^20[0-9]{2}(0[1-9]|1[0-2])''');
        PREPARE s FROM @q; EXECUTE s; DEALLOCATE PREPARE s;

        SET vMinDt = STR_TO_DATE(CONCAT(IFNULL(@vMin, DATE_FORMAT(vCurMon, '%Y%m')), '01'), '%Y%m%d');
        SET vMinDt = GREATEST(vMinDt, DATE_SUB(vCurMon, INTERVAL pMaxBackMonths MONTH));  
        SET vMinDt = LEAST(vMinDt, vCurMon);                                              
        SET vMin = DATE_FORMAT(vMinDt, '%Y%m');
        SET vMonths = TIMESTAMPDIFF(MONTH, vMinDt, vCurMon) + pAheadMonths;               

        
        SET vList = CONCAT('PARTITION p_first VALUES LESS THAN (''', vMin, ''')');
        WHILE vI <= vMonths DO
            SET vList = CONCAT(vList, ',PARTITION p', ufn_part_month(vMinDt, vI),
                               ' VALUES LESS THAN (''', ufn_part_month(vMinDt, vI + 1), ''')');
            SET vI = vI + 1;
        END WHILE;
        SET vList = CONCAT(vList, ',PARTITION p_max VALUES LESS THAN (MAXVALUE)');

        SET @q = CONCAT('ALTER TABLE `', pTable, '` DROP PRIMARY KEY, ADD PRIMARY KEY (`', pPkCol, '`,`', pDateCol,
                        '`) PARTITION BY RANGE COLUMNS(`', pDateCol, '`) (', vList, ')');
        PREPARE s FROM @q; EXECUTE s; DEALLOCATE PREPARE s;
        SELECT CONCAT(pTable, ': 파티션 전환 완료 (최소월 ', vMin, ')') AS msg;
    END IF;
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'STRICT_TRANS_TABLES,ERROR_FOR_DIVISION_BY_ZERO,NO_AUTO_CREATE_USER,NO_ENGINE_SUBSTITUTION' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_uca1400_ai_ci */ ;
DELIMITER ;;
CREATE PROCEDURE IF NOT EXISTS `usp_partition_maintain`(IN pTable VARCHAR(64), IN pAheadMonths INT, IN pRetainMonths INT)
    SQL SECURITY INVOKER
BEGIN
    DECLARE vCurMon DATE DEFAULT DATE_FORMAT(CURDATE(), '%Y-%m-01');
    DECLARE vLast CHAR(6);
    DECLARE vM DATE;
    DECLARE vEnd DATE;
    DECLARE vName VARCHAR(16) CHARACTER SET ascii;
    DECLARE vCutName VARCHAR(16) CHARACTER SET ascii DEFAULT 'p000000';
    DECLARE vDone INT DEFAULT 0;
    DECLARE vPart VARCHAR(64);
    
    DECLARE cur CURSOR FOR
        SELECT PARTITION_NAME FROM information_schema.PARTITIONS
         WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = pTable
           AND PARTITION_NAME REGEXP '^p[0-9]{6}$' AND PARTITION_NAME < vCutName
         ORDER BY PARTITION_NAME;
    DECLARE CONTINUE HANDLER FOR NOT FOUND SET vDone = 1;

    IF NOT EXISTS (SELECT 1 FROM information_schema.PARTITIONS
                    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = pTable AND PARTITION_NAME = 'p_max') THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '파티션 테이블이 아니거나 p_max 파티션이 없습니다';
    END IF;

    SELECT MAX(SUBSTR(PARTITION_NAME, 2)) INTO vLast FROM information_schema.PARTITIONS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = pTable AND PARTITION_NAME REGEXP '^p[0-9]{6}$';
    SET vM = IF(vLast IS NULL, vCurMon, DATE_ADD(STR_TO_DATE(CONCAT(vLast, '01'), '%Y%m%d'), INTERVAL 1 MONTH));
    SET vEnd = DATE_ADD(vCurMon, INTERVAL pAheadMonths MONTH);

    
    WHILE vM <= vEnd DO
        SET vName = CONCAT('p', DATE_FORMAT(vM, '%Y%m'));
        SET @q = CONCAT('ALTER TABLE `', pTable, '` REORGANIZE PARTITION p_max INTO (PARTITION ', vName,
                        ' VALUES LESS THAN (''', DATE_FORMAT(DATE_ADD(vM, INTERVAL 1 MONTH), '%Y%m'),
                        '''), PARTITION p_max VALUES LESS THAN (MAXVALUE))');
        PREPARE s FROM @q; EXECUTE s; DEALLOCATE PREPARE s;
        SET vM = DATE_ADD(vM, INTERVAL 1 MONTH);
    END WHILE;

    IF pRetainMonths IS NOT NULL THEN
        SET vCutName = CONCAT('p', DATE_FORMAT(DATE_SUB(vCurMon, INTERVAL pRetainMonths MONTH), '%Y%m'));
        OPEN cur;
        lp: LOOP
            FETCH cur INTO vPart;
            IF vDone = 1 THEN LEAVE lp; END IF;
            SET @q = CONCAT('ALTER TABLE `', pTable, '` DROP PARTITION ', vPart);
            PREPARE s FROM @q; EXECUTE s; DEALLOCATE PREPARE s;
        END LOOP;
        CLOSE cur;
    END IF;
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'STRICT_TRANS_TABLES,ERROR_FOR_DIVISION_BY_ZERO,NO_AUTO_CREATE_USER,NO_ENGINE_SUBSTITUTION' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_uca1400_ai_ci */ ;
DELIMITER ;;
CREATE PROCEDURE IF NOT EXISTS `usp_partition_maintain_all`(IN pAheadMonths INT, IN pRetainMonths INT)
    SQL SECURITY INVOKER
BEGIN
    DECLARE vI INT DEFAULT 1;
    DECLARE vTbl VARCHAR(64);

    IF GET_LOCK('securance_partition_maint', 0) = 1 THEN
        WHILE vI <= 4 DO
            SET vTbl = ELT(vI, 'tb_data_rcv', 'tb_data_rcv_anal', 'tb_data_rcv_log', 'tb_data_rcv_state');
            BEGIN
                DECLARE vMsg TEXT DEFAULT NULL;
                DECLARE CONTINUE HANDLER FOR SQLEXCEPTION
                BEGIN
                    GET DIAGNOSTICS CONDITION 1 vMsg = MESSAGE_TEXT;
                    INSERT INTO tb_partition_maint_log (table_name, result, message) VALUES (vTbl, 'FAIL', LEFT(vMsg, 500));
                END;
                CALL usp_partition_maintain(vTbl, pAheadMonths, pRetainMonths);
            END;
            SET vI = vI + 1;
        END WHILE;
        DO RELEASE_LOCK('securance_partition_maint');
    END IF;
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE PROCEDURE IF NOT EXISTS `usp_process_analysis`(
    IN `vRcvId` BIGINT,
    IN `vRcvDate` VARCHAR(20),
    IN `vDtlIp` VARCHAR(20),
    IN `vDtlNo` INT,
    IN `vDtlId` BIGINT,
    IN `vLocId` BIGINT,
    IN `vGrpId` BIGINT,
    IN `vBinData` LONGBLOB,
    IN `vLoopIdx` INT
)
    SQL SECURITY INVOKER
BEGIN
    CALL usp_process_analysis_v4(
        vRcvId, vRcvDate, vDtlIp, vDtlNo,
        vDtlId, vLocId, vGrpId, vBinData, vLoopIdx
    );
END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'STRICT_TRANS_TABLES,ERROR_FOR_DIVISION_BY_ZERO,NO_AUTO_CREATE_USER,NO_ENGINE_SUBSTITUTION' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_uca1400_ai_ci */ ;
DELIMITER ;;
CREATE PROCEDURE IF NOT EXISTS `usp_process_analysis_v4`(
    IN `vRcvId` BIGINT,
    IN `vRcvDate` VARCHAR(20),
    IN `vDtlIp` VARCHAR(20),
    IN `vDtlNo` INT,
    IN `vDtlId` BIGINT,
    IN `vLocId` BIGINT,
    IN `vGrpId` BIGINT,
    IN `vBinData` LONGBLOB,
    IN `vLoopIdx` INT
)
    SQL SECURITY INVOKER
proc_main: BEGIN


    DECLARE vOffset INT DEFAULT 0;
    DECLARE vLaneDtlId BIGINT DEFAULT NULL;
    DECLARE vLaneDtlNo INT DEFAULT NULL;
    DECLARE vLaneLocId BIGINT DEFAULT NULL;
    DECLARE vLaneGrpId BIGINT DEFAULT NULL;
    DECLARE vLaneCnt INT DEFAULT 0;
    DECLARE vDataTp VARCHAR(5) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vTypeDesc VARCHAR(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vDescGate VARCHAR(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;

    DECLARE vH_Stx, vH_Ver, vH_Cmd, vH_SubCmd, vH_Obj, vH_InfoLen CHAR(2) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vH_PktChk, vH_Etx CHAR(2) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vH_PktLen, vH_Opt, vH_Cnt, vH_DataLen, vH_ChkSum CHAR(4) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vH_Addr VARCHAR(26) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vH_GateName VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;

    DECLARE vH_GLaneCnt, vH_GLaneNo, vH_GType, vH_UserMode, vH_SecMode CHAR(2) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vH_Time, vH_UserCnt CHAR(2) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vH_TotCnt, vH_OpSen1, vH_SafeSen, vH_OpSen2 CHAR(8) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vH_OutStat VARCHAR(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vH_GateOpStat VARCHAR(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vH_OptSen VARCHAR(40) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;

    
    DECLARE vH_MotorCnt, vH_MasterInCnt CHAR(8) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;

    
    
    DECLARE vH_Header VARCHAR(54) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vH_Tail CHAR(8) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;

    DECLARE vB_Cmd, vB_ErrChk, vB_GateType, vB_UserMode, vB_SecMode TINYINT UNSIGNED;
    DECLARE vB_Op1, vB_Op2, vB_Op3, vB_Op4 TINYINT UNSIGNED;
    DECLARE vB_Op5, vB_Op6, vB_Op7, vB_Op8 TINYINT UNSIGNED;
    DECLARE vB_GSt1, vB_GSt2, vB_GSt3, vB_GSt4 TINYINT UNSIGNED;
    DECLARE vB_GSt5, vB_GSt6, vB_GSt7, vB_GSt8 TINYINT UNSIGNED;
    DECLARE vB_GSt9, vB_GSt10, vB_GSt11, vB_GSt12 TINYINT UNSIGNED;

    SET vOffset = vLoopIdx * 74;

    
    
    
    
    
    IF LENGTH(vBinData) < (146 + vOffset) THEN
        LEAVE proc_main;
    END IF;

    SET vH_Stx = HEX(SUBSTR(vBinData, 1, 1));
    SET vH_PktLen = HEX(SUBSTR(vBinData, 2, 2));
    SET vH_Ver = HEX(SUBSTR(vBinData, 4, 1));
    SET vH_Opt = HEX(SUBSTR(vBinData, 5, 2));
    SET vH_Addr = HEX(SUBSTR(vBinData, 7, 13));
    SET vH_Cmd = HEX(SUBSTR(vBinData, 20, 1));
    SET vH_SubCmd = HEX(SUBSTR(vBinData, 21, 1));
    SET vH_Obj = HEX(SUBSTR(vBinData, 22, 1));
    SET vH_InfoLen = HEX(SUBSTR(vBinData, 23, 1));
    SET vH_Cnt = HEX(SUBSTR(vBinData, 24, 2));
    SET vH_DataLen = HEX(SUBSTR(vBinData, 26, 2));
    SET vH_GateName = HEX(SUBSTR(vBinData, 28, 32));
    

    SET vH_GLaneCnt = HEX(SUBSTR(vBinData, 72, 1));
    SET vH_GLaneNo = HEX(SUBSTR(vBinData, 73 + vOffset, 1));

    IF vH_GLaneNo = '00' THEN
        LEAVE proc_main;
    END IF;

    
    
    
    
    
    SELECT dtl_id, dtl_no, loc_id, grp_id
      INTO vLaneDtlId, vLaneDtlNo, vLaneLocId, vLaneGrpId
      FROM tb_gate_dtl
     WHERE use_yn = 'Y'
       AND loc_id = vLocId AND grp_id = vGrpId
       AND dtl_ip = vDtlIp
       AND dtl_lane_no = CONV(vH_GLaneNo, 16, 10)
     ORDER BY dtl_id
     LIMIT 1;

    
    
    IF vLaneDtlId IS NULL THEN
        SELECT COUNT(*) INTO vLaneCnt
          FROM tb_gate_dtl
         WHERE use_yn = 'Y' AND dtl_ip = vDtlIp AND dtl_lane_no = CONV(vH_GLaneNo, 16, 10);
        IF vLaneCnt = 1 THEN
            SELECT dtl_id, dtl_no, loc_id, grp_id
              INTO vLaneDtlId, vLaneDtlNo, vLaneLocId, vLaneGrpId
              FROM tb_gate_dtl
             WHERE use_yn = 'Y' AND dtl_ip = vDtlIp AND dtl_lane_no = CONV(vH_GLaneNo, 16, 10)
             LIMIT 1;
        END IF;
    END IF;

    IF vLaneDtlId IS NOT NULL THEN
        SET vDtlId = vLaneDtlId;
        SET vDtlNo = IFNULL(vLaneDtlNo, vDtlNo);
        SET vLocId = IFNULL(vLaneLocId, vLocId);
        SET vGrpId = IFNULL(vLaneGrpId, vGrpId);
    END IF;

    SET vH_GType = HEX(SUBSTR(vBinData, 74 + vOffset, 1));
    SET vH_UserMode = HEX(SUBSTR(vBinData, 75 + vOffset, 1));
    SET vH_SecMode = HEX(SUBSTR(vBinData, 76 + vOffset, 1));
    SET vH_Time = HEX(SUBSTR(vBinData, 77 + vOffset, 1));
    SET vH_UserCnt = HEX(SUBSTR(vBinData, 78 + vOffset, 1));
    SET vH_TotCnt = HEX(SUBSTR(vBinData, 79 + vOffset, 4));
    SET vH_OpSen1 = HEX(SUBSTR(vBinData, 83 + vOffset, 4));
    SET vH_SafeSen = HEX(SUBSTR(vBinData, 87 + vOffset, 4));
    SET vH_OpSen2 = HEX(SUBSTR(vBinData, 91 + vOffset, 4));
    SET vH_OptSen = HEX(SUBSTR(vBinData, 95 + vOffset, 20));
    SET vH_OutStat = HEX(SUBSTR(vBinData, 115 + vOffset, 8));
    SET vH_GateOpStat = HEX(SUBSTR(vBinData, 131 + vOffset, 16));
    SET vH_ChkSum = HEX(SUBSTR(vBinData, LENGTH(vBinData)-3, 2));
    SET vH_PktChk = HEX(SUBSTR(vBinData, LENGTH(vBinData)-1, 1));
    SET vH_Etx = HEX(SUBSTR(vBinData, LENGTH(vBinData), 1));

    
    SET vH_MotorCnt = HEX(SUBSTR(vBinData, 123 + vOffset, 4));
    SET vH_MasterInCnt = HEX(SUBSTR(vBinData, 127 + vOffset, 4));

    
    
    SET vH_Header = HEX(SUBSTR(vBinData, 1, 27));
    SET vH_Tail = HEX(SUBSTR(vBinData, LENGTH(vBinData) - 3, 4));

    SET vB_Cmd = ORD(SUBSTR(vBinData, 22, 1));
    SET vB_ErrChk = ORD(SUBSTR(vBinData, 114 + vOffset, 1));

    SET vB_Op1 = ORD(SUBSTR(vBinData, 83 + vOffset, 1));
    SET vB_Op2 = ORD(SUBSTR(vBinData, 84 + vOffset, 1));
    SET vB_Op3 = ORD(SUBSTR(vBinData, 85 + vOffset, 1));
    SET vB_Op4 = ORD(SUBSTR(vBinData, 86 + vOffset, 1));
    SET vB_Op5 = ORD(SUBSTR(vBinData, 91 + vOffset, 1));
    SET vB_Op6 = ORD(SUBSTR(vBinData, 92 + vOffset, 1));
    SET vB_Op7 = ORD(SUBSTR(vBinData, 93 + vOffset, 1));
    SET vB_Op8 = ORD(SUBSTR(vBinData, 94 + vOffset, 1));

    SET vB_GSt1 = ORD(SUBSTR(vBinData, 131 + vOffset, 1));
    SET vB_GSt2 = ORD(SUBSTR(vBinData, 132 + vOffset, 1));
    SET vB_GSt3 = ORD(SUBSTR(vBinData, 133 + vOffset, 1));
    SET vB_GSt4 = ORD(SUBSTR(vBinData, 134 + vOffset, 1));
    SET vB_GSt5 = ORD(SUBSTR(vBinData, 135 + vOffset, 1));
    SET vB_GSt6 = ORD(SUBSTR(vBinData, 136 + vOffset, 1));
    SET vB_GSt7 = ORD(SUBSTR(vBinData, 137 + vOffset, 1));
    SET vB_GSt8 = ORD(SUBSTR(vBinData, 138 + vOffset, 1));
    SET vB_GSt9 = ORD(SUBSTR(vBinData, 139 + vOffset, 1));
    SET vB_GSt10 = ORD(SUBSTR(vBinData, 140 + vOffset, 1));
    SET vB_GSt11 = ORD(SUBSTR(vBinData, 141 + vOffset, 1));
    SET vB_GSt12 = ORD(SUBSTR(vBinData, 142 + vOffset, 1));

    SET vB_GateType = ORD(SUBSTR(vBinData, 74 + vOffset, 1));
    SET vB_UserMode = ORD(SUBSTR(vBinData, 75 + vOffset, 1));
    SET vB_SecMode = ORD(SUBSTR(vBinData, 76 + vOffset, 1));

    SET vDescGate = CAST(CONVERT(SUBSTR(vBinData, 28, 32) USING EUCKR) AS CHAR CHARACTER SET utf8mb4);
    SET vTypeDesc = IF(vDescGate REGEXP '[`~!#$%^&*|\\\'\";:\/?]' = 0, vDescGate, vH_GateName);

    SET vDataTp = CASE
        WHEN vB_Op1 = 3 OR vB_Op2 = 3 OR vB_Op3 = 3 OR vB_Op4 = 3 OR
             vB_Op5 = 3 OR vB_Op6 = 3 OR vB_Op7 = 3 OR vB_Op8 = 3 OR
             ORD(SUBSTR(vBinData, 87 + vOffset, 1)) = 3 OR
             ORD(SUBSTR(vBinData, 88 + vOffset, 1)) = 3 OR
             ORD(SUBSTR(vBinData, 89 + vOffset, 1)) = 3 OR
             ORD(SUBSTR(vBinData, 90 + vOffset, 1)) = 3 OR
             vB_GSt9 = 3 OR vB_GSt10 = 3 OR vB_GSt11 = 3
        THEN 'PLM'
        WHEN vB_GSt1 = 1 OR vB_GSt2 = 1 OR vB_GSt3 = 1 OR vB_GSt4 = 1 OR
             vB_GSt5 = 1 OR vB_GSt6 = 1 OR vB_GSt7 = 1 OR vB_GSt8 = 1 OR
             vB_GSt12 = 1 OR (vB_GSt5 = 1 AND vB_GSt6 = 1) OR
             (vB_GSt5 = 0 AND vB_GSt6 = 1)
        THEN 'EVT'
        WHEN vB_GSt5 <= 15 THEN 'STA'
        ELSE 'NOR'
    END;

    IF vB_Cmd = 77 AND vB_ErrChk = 3 THEN
        INSERT INTO tb_data_rcv_anal (
            anal_date, dtl_id, dtl_ip, dtl_no, dtl_lane_no, dtl_type, dtl_type_cd,
            loc_id, grp_id, rcv_date, rcv_id,
            anal_type, anal_tp, resolve_yn, err_type, desc_gate_name, fire_close_yn,

            anal_data_object_code,

            
            obj_cd, rcv_raw,
            anal_data_motor_operation_count, anal_data_master_in_total_count,
            desc_gate_ip, desc_motor_count, desc_master_in_total,

            
            anal_header, anal_data, anal_tail,

            desc_data_info_length, desc_gate_lane_count, desc_gate_lane_number,
            desc_inout_time, desc_user_count, desc_total_count,

            desc_gate_type, desc_user_mode, user_mode_cd,
            desc_security_mode, security_mode_cd,

            desc_operation01, desc_operation02, desc_operation03, desc_operation04,
            desc_operation05, desc_operation06, desc_operation07, desc_operation08,
            desc_gate_status01, desc_gate_status02, desc_gate_status03, desc_gate_status04,
            desc_gate_status05, desc_gate_status06, desc_gate_status07, desc_gate_status08,
            desc_gate_status09, desc_gate_status10, desc_gate_status11, desc_gate_status12
        ) VALUES (
            DATE_FORMAT(NOW(),'%Y%m%d%H%i'), vDtlId, vDtlIp, vDtlNo, CONV(vH_GLaneNo, 16, 10),
            vB_GateType, CAST(vB_GateType AS CHAR),
            vLocId, vGrpId, vRcvDate, vRcvId,
            'B', vDataTp, 'N', vB_ErrChk, vTypeDesc, 'N',

            vH_Obj,

            vH_Obj, HEX(vBinData),
            vH_MotorCnt, vH_MasterInCnt,
            
            
            
            
            
            
            
            
            
            
            
            
            
            
            
            
            
            
            
            
            
            
            
            
            
            
            
            
            vDtlIp, LEAST(CONV(vH_MotorCnt, 16, 10), 2147483647), LEAST(CONV(vH_MasterInCnt, 16, 10), 2147483647),

            vH_Header, vH_GateOpStat, vH_Tail,

            CONV(vH_InfoLen, 16, 10), CONV(vH_GLaneCnt, 16, 10), CONV(vH_GLaneNo, 16, 10),
            CONV(vH_Time, 16, 10), CONV(vH_UserCnt, 16, 10), CONV(vH_TotCnt, 16, 10),

            ufnc_get_gate_type(vB_GateType),
            ufnc_get_user_mode(vB_UserMode), CAST(vB_UserMode AS CHAR),
            ufnc_get_security_mode(vB_SecMode), CAST(vB_SecMode AS CHAR),

            ufnc_get_sensor_error(vB_Op1, 'S00'),
            ufnc_get_sensor_error(vB_Op2, 'S01'),
            ufnc_get_sensor_error(vB_Op3, 'S02'),
            ufnc_get_sensor_error(vB_Op4, 'S03'),
            ufnc_get_sensor_error(vB_Op5, 'S08'),
            ufnc_get_sensor_error(vB_Op6, 'S09'),
            ufnc_get_sensor_error(vB_Op7, 'S10'),
            ufnc_get_sensor_error(vB_Op8, 'S11'),

            ufnc_get_gate_status(vB_GSt1, 'GST01'),
            ufnc_get_gate_status(vB_GSt2, 'GST02'),
            ufnc_get_gate_status(vB_GSt3, 'GST03'),
            ufnc_get_gate_status(vB_GSt4, 'GST04'),
            ufnc_get_gate_status(vB_GSt5, 'GST05'),
            ufnc_get_gate_status(vB_GSt6, 'GST06'),
            ufnc_get_gate_status(vB_GSt7, 'GST07'),
            ufnc_get_gate_status(vB_GSt8, 'GST08'),
            ufnc_get_gate_status(vB_GSt9, 'GST09'),
            ufnc_get_gate_status(vB_GSt10, 'GST10'),
            ufnc_get_gate_status(vB_GSt11, 'GST11'),
            ufnc_get_gate_status(vB_GSt12, 'GST12')
        );
    END IF;

    IF vB_Cmd = 77 THEN
        IF vB_ErrChk = 0 THEN
            UPDATE tb_data_rcv_anal
            SET resolve_yn = 'Y', resolve_date = NOW(), resolve_user = 'SYSTEM'
            WHERE err_type = 3 AND resolve_yn = 'N'
              AND loc_id = vLocId AND grp_id = vGrpId
              AND dtl_ip = vDtlIp AND dtl_lane_no = CONV(vH_GLaneNo, 16, 10)
              AND has_error_event = 1
              AND anal_date >= DATE_FORMAT(DATE_SUB(NOW(), INTERVAL 3 HOUR),'%Y%m%d%H00');
        END IF;

        IF vB_GSt7 = 0 THEN
            UPDATE tb_data_rcv_anal
            SET resolve_yn = 'Y', resolve_date = NOW(), resolve_user = 'SYSTEM'
            WHERE err_type = 3 AND resolve_yn = 'N'
              AND loc_id = vLocId AND grp_id = vGrpId
              AND dtl_ip = vDtlIp AND dtl_lane_no = CONV(vH_GLaneNo, 16, 10)
              AND desc_gate_status07 LIKE '%FIRE%'
              AND anal_date >= DATE_FORMAT(DATE_SUB(NOW(), INTERVAL 1 DAY),'%Y%m%d%H00');
        END IF;

        IF vB_GSt10 = 0 AND vB_GSt11 = 0 THEN
            UPDATE tb_data_rcv_anal
            SET resolve_yn = 'Y', resolve_date = NOW(), resolve_user = 'SYSTEM'
            WHERE err_type = 3 AND resolve_yn = 'N'
              AND loc_id = vLocId AND grp_id = vGrpId
              AND dtl_ip = vDtlIp AND dtl_lane_no = CONV(vH_GLaneNo, 16, 10)
              AND (desc_gate_status10 LIKE '%MOTOR%' OR desc_gate_status11 LIKE '%MOTOR%')
              AND anal_date >= DATE_FORMAT(DATE_SUB(NOW(), INTERVAL 10 MINUTE),'%Y%m%d%H%i');
        END IF;
    END IF;

END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'STRICT_TRANS_TABLES,ERROR_FOR_DIVISION_BY_ZERO,NO_AUTO_CREATE_USER,NO_ENGINE_SUBSTITUTION' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_uca1400_ai_ci */ ;
DELIMITER ;;
CREATE PROCEDURE IF NOT EXISTS `usp_process_status`(
    IN `vBinData` LONGBLOB,
    IN `vDtlId` BIGINT,
    IN `vDtlIp` VARCHAR(20),
    IN `vDtlNo` INT,
    IN `vLocId` BIGINT,
    IN `vGrpId` BIGINT,
    IN `vLoopIdx` INT
)
    SQL SECURITY INVOKER
proc_main: BEGIN
    DECLARE vDateKey VARCHAR(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vB_Cmd TINYINT UNSIGNED;

    DECLARE vOffset INT DEFAULT 0;
    DECLARE vRealLaneNo INT DEFAULT 1;
    DECLARE vLaneDtlId BIGINT DEFAULT NULL;
    DECLARE vLaneDtlNo INT DEFAULT NULL;
    DECLARE vLaneLocId BIGINT DEFAULT NULL;
    DECLARE vLaneGrpId BIGINT DEFAULT NULL;
    DECLARE vLaneCnt INT DEFAULT 0;

    DECLARE CURR_TOT INT UNSIGNED DEFAULT 0;
    DECLARE CURR_DOOR INT UNSIGNED DEFAULT 0;
    DECLARE CURR_IN INT UNSIGNED DEFAULT 0;

    DECLARE PREV_TOT INT UNSIGNED DEFAULT 0;
    DECLARE PREV_DOOR INT UNSIGNED DEFAULT 0;
    DECLARE PREV_IN INT UNSIGNED DEFAULT 0;
    
    DECLARE vNoPrev TINYINT DEFAULT 0;

    DECLARE vB_GateType TINYINT UNSIGNED;
    DECLARE vB_UserMode TINYINT UNSIGNED;
    DECLARE vB_SecMode TINYINT UNSIGNED;
    DECLARE vB_InOutTime TINYINT UNSIGNED;

    SET vDateKey = DATE_FORMAT(NOW(), '%Y%m%d%H%i');

    SET vOffset = vLoopIdx * 74;

    SET vRealLaneNo = ORD(SUBSTR(vBinData, 73 + vOffset, 1));
    IF vRealLaneNo = 0 THEN
        LEAVE proc_main;
    END IF;

    
    
    
    
    
    
    IF HEX(SUBSTR(vBinData, 74 + vOffset, 40)) = '00000000000000000000000000000000000000000000000000000000000000000000000000000000'
       AND HEX(SUBSTR(vBinData, 115 + vOffset, 32)) = '0000000000000000000000000000000000000000000000000000000000000000'
       AND (ORD(SUBSTR(vBinData, 114 + vOffset, 1)) = 0 OR ORD(SUBSTR(vBinData, 114 + vOffset, 1)) >= 3) THEN
        LEAVE proc_main;
    END IF;

    
    
    
    
    
    SELECT dtl_id, dtl_no, loc_id, grp_id
      INTO vLaneDtlId, vLaneDtlNo, vLaneLocId, vLaneGrpId
      FROM tb_gate_dtl
     WHERE use_yn = 'Y'
       AND loc_id = vLocId AND grp_id = vGrpId
       AND dtl_ip = vDtlIp
       AND dtl_lane_no = vRealLaneNo
     ORDER BY dtl_id
     LIMIT 1;

    
    
    IF vLaneDtlId IS NULL THEN
        SELECT COUNT(*) INTO vLaneCnt
          FROM tb_gate_dtl
         WHERE use_yn = 'Y' AND dtl_ip = vDtlIp AND dtl_lane_no = vRealLaneNo;
        IF vLaneCnt = 1 THEN
            SELECT dtl_id, dtl_no, loc_id, grp_id
              INTO vLaneDtlId, vLaneDtlNo, vLaneLocId, vLaneGrpId
              FROM tb_gate_dtl
             WHERE use_yn = 'Y' AND dtl_ip = vDtlIp AND dtl_lane_no = vRealLaneNo
             LIMIT 1;
        END IF;
    END IF;

    IF vLaneDtlId IS NOT NULL THEN
        SET vDtlId = vLaneDtlId;
        SET vDtlNo = IFNULL(vLaneDtlNo, vDtlNo);
        SET vLocId = IFNULL(vLaneLocId, vLocId);
        SET vGrpId = IFNULL(vLaneGrpId, vGrpId);
    END IF;

    SET vB_Cmd = ORD(SUBSTR(vBinData, 22, 1));

    IF ORD(SUBSTR(vBinData, 1, 1)) = 2 AND vB_Cmd = 77 THEN

        SET CURR_TOT = (ORD(SUBSTR(vBinData, 79 + vOffset, 1)) * 16777216) +
                       (ORD(SUBSTR(vBinData, 80 + vOffset, 1)) * 65536) +
                       (ORD(SUBSTR(vBinData, 81 + vOffset, 1)) * 256) +
                       ORD(SUBSTR(vBinData, 82 + vOffset, 1));

        SET CURR_DOOR = (ORD(SUBSTR(vBinData, 123 + vOffset, 1)) * 16777216) +
                        (ORD(SUBSTR(vBinData, 124 + vOffset, 1)) * 65536) +
                        (ORD(SUBSTR(vBinData, 125 + vOffset, 1)) * 256) +
                        ORD(SUBSTR(vBinData, 126 + vOffset, 1));

        SET CURR_IN = (ORD(SUBSTR(vBinData, 127 + vOffset, 1)) * 16777216) +
                      (ORD(SUBSTR(vBinData, 128 + vOffset, 1)) * 65536) +
                      (ORD(SUBSTR(vBinData, 129 + vOffset, 1)) * 256) +
                      ORD(SUBSTR(vBinData, 130 + vOffset, 1));

        SET vB_GateType = ORD(SUBSTR(vBinData, 74 + vOffset, 1));
        SET vB_UserMode = ORD(SUBSTR(vBinData, 75 + vOffset, 1));
        SET vB_SecMode = ORD(SUBSTR(vBinData, 76 + vOffset, 1));
        SET vB_InOutTime = ORD(SUBSTR(vBinData, 77 + vOffset, 1));

        
        SET PREV_TOT = NULL;
        SET PREV_DOOR = NULL;
        SET PREV_IN = NULL;

        SELECT opr_total_count, opr_door_total, opr_in_total
          INTO PREV_TOT, PREV_DOOR, PREV_IN
          FROM tb_opr_status
         WHERE dtl_ip      = vDtlIp
           AND dtl_lane_no = vRealLaneNo
           AND loc_id      = vLocId AND grp_id = vGrpId
           AND use_yn      = 'Y'
           AND opr_date    <  vDateKey
         ORDER BY opr_date DESC, opr_seq DESC
         LIMIT 1;

        SET vNoPrev = IF(PREV_TOT IS NULL, 1, 0);
        SET PREV_TOT  = IFNULL(PREV_TOT, 0);
        SET PREV_DOOR = IFNULL(PREV_DOOR, 0);
        SET PREV_IN   = IFNULL(PREV_IN, 0);

        
        
        IF vNoPrev = 1 THEN
            IF CURR_TOT  > 2147483647 THEN SET PREV_TOT  = CURR_TOT;  END IF;
            IF CURR_DOOR > 2147483647 THEN SET PREV_DOOR = CURR_DOOR; END IF;
            IF CURR_IN   > 2147483647 THEN SET PREV_IN   = CURR_IN;   END IF;
        END IF;

        
        
        
        INSERT INTO tb_opr_status (
            opr_date, opr_seq,
            dtl_id, dtl_ip, dtl_no,
            dtl_lane_no,
            loc_id, grp_id,
            opr_user_count, opr_total_count, opr_before_total,
            opr_door_count, opr_door_total,  opr_door_before,
            opr_in_count,   opr_in_total,    opr_in_before,
            opr_out_count,  opr_out_total,   opr_out_before,
            opr_lane_no,
            opr_gate_type,
            opr_user_mode,     opr_user_mode_desc,
            opr_security_mode, opr_security_mode_desc,
            opr_inout_time,
            reg_user, reg_date, mod_user, mod_date
        ) VALUES (
            vDateKey, 1,
            vDtlId, vDtlIp, vDtlNo,
            vRealLaneNo,
            vLocId, vGrpId,
            LEAST(GREATEST(CAST(CURR_TOT  AS SIGNED) - CAST(PREV_TOT  AS SIGNED), 0), 2147483647), CURR_TOT, PREV_TOT,
            LEAST(GREATEST(CAST(CURR_DOOR AS SIGNED) - CAST(PREV_DOOR AS SIGNED), 0), 2147483647), CURR_DOOR, PREV_DOOR,
            LEAST(GREATEST(CAST(CURR_IN   AS SIGNED) - CAST(PREV_IN   AS SIGNED), 0), 2147483647), CURR_IN,  PREV_IN,
            GREATEST(
                LEAST(GREATEST(CAST(CURR_TOT AS SIGNED) - CAST(PREV_TOT AS SIGNED), 0), 2147483647)
              - LEAST(GREATEST(CAST(CURR_IN  AS SIGNED) - CAST(PREV_IN  AS SIGNED), 0), 2147483647),
            0),
            GREATEST(CAST(CURR_TOT AS SIGNED) - CAST(CURR_IN AS SIGNED), 0),
            GREATEST(CAST(PREV_TOT AS SIGNED) - CAST(PREV_IN AS SIGNED), 0),
            vRealLaneNo,
            CASE vB_GateType WHEN 1 THEN 'SR-1400' WHEN 2 THEN 'Flap' WHEN 3 THEN 'Turn' WHEN 4 THEN 'Fast' ELSE CAST(vB_GateType AS CHAR) END,
            CAST(vB_UserMode AS CHAR), ufnc_get_user_mode(vB_UserMode),
            CAST(vB_SecMode AS CHAR),  ufnc_get_security_mode(vB_SecMode),
            vB_InOutTime,
            'system', NOW(), 'system', NOW()
        )
        ON DUPLICATE KEY UPDATE
            dtl_no                  = VALUES(dtl_no),
            opr_user_count          = LEAST(GREATEST(CAST(CURR_TOT  AS SIGNED) - CAST(opr_before_total AS SIGNED), 0), 2147483647),
            opr_total_count         = CURR_TOT,
            opr_door_count          = LEAST(GREATEST(CAST(CURR_DOOR AS SIGNED) - CAST(opr_door_before  AS SIGNED), 0), 2147483647),
            opr_door_total          = CURR_DOOR,
            opr_in_count            = LEAST(GREATEST(CAST(CURR_IN   AS SIGNED) - CAST(opr_in_before    AS SIGNED), 0), 2147483647),
            opr_in_total            = CURR_IN,
            opr_out_count           = GREATEST(
                                            LEAST(GREATEST(CAST(CURR_TOT  AS SIGNED) - CAST(opr_before_total AS SIGNED), 0), 2147483647)
                                          - LEAST(GREATEST(CAST(CURR_IN   AS SIGNED) - CAST(opr_in_before    AS SIGNED), 0), 2147483647),
                                        0),
            opr_out_total           = GREATEST(CAST(CURR_TOT AS SIGNED) - CAST(CURR_IN AS SIGNED), 0),
            opr_lane_no             = VALUES(opr_lane_no),
            opr_gate_type           = VALUES(opr_gate_type),
            opr_user_mode           = VALUES(opr_user_mode),
            opr_user_mode_desc      = VALUES(opr_user_mode_desc),
            opr_security_mode      = VALUES(opr_security_mode),
            opr_security_mode_desc = VALUES(opr_security_mode_desc),
            opr_inout_time          = VALUES(opr_inout_time),
            mod_date                = NOW();

    END IF;

END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_general_ci */ ;
DELIMITER ;;
CREATE PROCEDURE IF NOT EXISTS `usp_rcv_data_raw`(
	IN `vRcvData` LONGTEXT,
	IN `vDtlIP` VARCHAR(20),
	IN `iLocId` INT,
	IN `iGrpId` INT,
	IN `iDtlId` INT,
	IN `iLaneNo` INT,
	IN `iGateType` INT,
	OUT `iRet` INT
)
    SQL SECURITY INVOKER
    COMMENT '수신 데이터 저장 및 분석 통합 처리 (Multi-Lane Support)'
BEGIN

    DECLARE vHeader VARCHAR(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vDataStr LONGTEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vDataInfo VARCHAR(150) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vDataLane LONGTEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vTail VARCHAR(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vDataLog LONGTEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci DEFAULT NULL;

    DECLARE vCleanData LONGTEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vBinData LONGBLOB;
    DECLARE iLogCnt INT DEFAULT 0;
    DECLARE iLaneCnt INT DEFAULT 0;
    DECLARE iLoopIdx INT DEFAULT 0;
    DECLARE vNewRcvID BIGINT;

    
    
    
    DECLARE vDtlNo INT DEFAULT 0;

    DECLARE iStatusUnitLen INT DEFAULT 74;
    DECLARE iLogUnitLen INT DEFAULT 36;

    DECLARE idxStatusStart INT;
    DECLARE idxStatusLen INT;
    DECLARE idxLogStart INT;

    SET iRet = 0;

    SET vCleanData = REPLACE(vRcvData, '-', '');

    IF LEFT(vCleanData, 2) = '02' THEN

        SET vBinData = UNHEX(vCleanData);

        SET iLogCnt = (ORD(SUBSTR(vBinData, 24, 1)) * 256) + ORD(SUBSTR(vBinData, 25, 1));

        SET iLaneCnt = ORD(SUBSTR(vBinData, 72, 1));
        IF iLaneCnt = 0 THEN SET iLaneCnt = 1; END IF;

        SET vHeader = LEFT(vRcvData, 80);

        SET vDataInfo = SUBSTR(vRcvData, 82, 134);

        SET idxStatusStart = 217;
        SET idxStatusLen = (iLaneCnt * iStatusUnitLen * 3) - 1;

        SET vDataLane = SUBSTR(vRcvData, idxStatusStart, idxStatusLen);

        SET idxLogStart = idxStatusStart + idxStatusLen + 1;

        IF iLogCnt > 0 THEN
            SET vDataLog = SUBSTR(vRcvData, idxLogStart, (iLogCnt * iLogUnitLen * 3) - 1);
        END IF;

        SET vTail = RIGHT(vRcvData, 11);

        SET vDataStr = SUBSTR(vRcvData, 82, LENGTH(vRcvData) - 92);

        
        
        SELECT dtl_no INTO vDtlNo
          FROM tb_gate_dtl
         WHERE dtl_id = iDtlId
         LIMIT 1;

        IF vDtlNo IS NULL THEN
            SET vDtlNo = 0;
        END IF;

        START TRANSACTION;

        INSERT INTO TB_DATA_RCV (
            loc_id, grp_id, dtl_id, dtl_ip, dtl_lane_no, dtl_type,
            rcv_header, rcv_data, rcv_data_info, rcv_data_lane, rcv_data_log, rcv_tail,
            reg_user, reg_date, mod_user, mod_date
        ) VALUES (
            iLocId, iGrpId, iDtlId, vDtlIP, iLaneNo, iGateType,
            vHeader, vDataStr, vDataInfo, vDataLane, vDataLog, vTail,
            'server', NOW(), 'state', NOW()
        );

        SET vNewRcvID = LAST_INSERT_ID();

        SET iLoopIdx = 0;

        WHILE iLoopIdx < iLaneCnt DO

            CALL usp_process_analysis(
                vNewRcvID, DATE_FORMAT(NOW(),'%Y%m%d%H%i'),
                vDtlIP, vDtlNo, iDtlId, iLocId, iGrpId,
                vBinData,
                iLoopIdx
            );

            CALL usp_process_status(
                vBinData,
                iDtlId, vDtlIP, vDtlNo, iLocId, iGrpId,
                iLoopIdx
            );

            SET iLoopIdx = iLoopIdx + 1;

        END WHILE;

        SET iRet = 1;

        COMMIT;

    ELSE
        INSERT INTO TB_DATA_RCV_FAIL (
            loc_id, grp_id, dtl_id, dtl_ip, dtl_lane_no, dtl_type,
            rcv_raw, reg_user, reg_date
        ) VALUES (
            iLocId, iGrpId, iDtlId, vDtlIP, iLaneNo, iGateType,
            vRcvData, 'server', NOW()
        );
        SET iRet = 1;
    END IF;

END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
/*!50003 SET @saved_sql_mode       = @@sql_mode */ ;
/*!50003 SET sql_mode              = 'NO_AUTO_VALUE_ON_ZERO' */ ;
/*!50003 SET @saved_cs_client      = @@character_set_client */ ;
/*!50003 SET @saved_cs_results     = @@character_set_results */ ;
/*!50003 SET @saved_col_connection = @@collation_connection */ ;
/*!50003 SET character_set_client  = utf8mb4 */ ;
/*!50003 SET character_set_results = utf8mb4 */ ;
/*!50003 SET collation_connection  = utf8mb4_uca1400_ai_ci */ ;
DELIMITER ;;
CREATE PROCEDURE IF NOT EXISTS `usp_rcv_log_anlz`(
	IN `gateAddr` VARCHAR(20),
	IN `laneNo` INT,
	IN `logData` VARCHAR(120)
)
    SQL SECURITY INVOKER
    COMMENT '수신 Log Data 분석 저장'
BEGIN

	 
    DECLARE vLocId   BIGINT;
    DECLARE vGrpId   BIGINT;
    DECLARE vDtlId   BIGINT;
    DECLARE vDtlNo   INT;
    DECLARE vDtlType TINYINT;
    DECLARE vLogRaw  VARCHAR(120) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vLogId   BIGINT DEFAULT NULL;
    DECLARE vLogRcvDate VARCHAR(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci DEFAULT NULL; 
    DECLARE vLogSeq  INT DEFAULT 0;

    
    DECLARE vEventTypeHex  VARCHAR(2) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vDoorStatusHex VARCHAR(2) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
    DECLARE vEventDesc     VARCHAR(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;

    
    SET vLogRaw = TRIM(REPLACE(logData, ' ', ''));

    
    SELECT log_id, rcv_date INTO vLogId, vLogRcvDate
      FROM tb_data_rcv_log
     WHERE dtl_ip  = gateAddr
       AND lane_no = laneNo
       AND log_raw = vLogRaw
     LIMIT 1;

    IF vLogId IS NOT NULL THEN

        
        UPDATE tb_data_rcv_log
           SET mod_date = DATE_FORMAT(NOW(),'%Y%m%d%H%i')
         WHERE log_id = vLogId
           AND rcv_date = vLogRcvDate;

    
    
    ELSEIF LENGTH(vLogRaw) >= 72
       AND EXISTS (SELECT 1 FROM tb_gate_dtl WHERE use_yn = 'Y' AND dtl_ip = gateAddr AND dtl_lane_no = laneNo) THEN

        

        
        SELECT loc_id, grp_id, dtl_id, dtl_no, dtl_type
          INTO vLocId, vGrpId, vDtlId, vDtlNo, vDtlType
          FROM tb_gate_dtl
         WHERE use_yn = 'Y'
           AND dtl_ip = gateAddr
           AND dtl_lane_no = laneNo
         LIMIT 1;

        
        
        
        
        
        INSERT INTO tb_log_seq (dtl_ip, lane_no, last_seq)
        VALUES (gateAddr, laneNo, LAST_INSERT_ID(1))
        ON DUPLICATE KEY UPDATE last_seq = LAST_INSERT_ID(last_seq + 1);
        SET vLogSeq = LAST_INSERT_ID();

        
        SET vEventTypeHex  = SUBSTR(vLogRaw,  1, 2);
        SET vDoorStatusHex = SUBSTR(vLogRaw, 17, 2);

        SET vEventDesc = CONCAT(
            CASE vEventTypeHex
                WHEN '01' THEN 'Access'
                WHEN '08' THEN 'Parking'
                WHEN '10' THEN 'Data Object'
                WHEN '18' THEN 'System'
                WHEN '20' THEN 'Communication'
                ELSE CONCAT('Unknown(0x', vEventTypeHex, ')')
            END,
            ' / Door ',
            CASE vDoorStatusHex
                WHEN '01' THEN 'Open'
                WHEN '02' THEN 'Close'
                ELSE CONCAT('Unknown(0x', vDoorStatusHex, ')')
            END
        );

        
        INSERT INTO tb_data_rcv_log (
            dtl_ip, lane_no, gate_ip, dtl_no, dtl_id, grp_id, loc_id, log_seq, dtl_type,
            rcv_date, mod_date, log_raw,
            event_desc, event_type, object_code, code, err_code,
            operation_mode, security_mode, module_no, reader_no,
            door_status, function_code,
            event_time, event_date, event_hour,
            user_data1, user_data2
        ) VALUES (
            gateAddr, laneNo, INET_ATON(gateAddr), vDtlNo, vDtlId, vGrpId, vLocId, vLogSeq, vDtlType,
            DATE_FORMAT(NOW(),'%Y%m%d%H%i'), DATE_FORMAT(NOW(),'%Y%m%d%H%i'), vLogRaw,
            vEventDesc,                              
            vEventTypeHex,                           
            SUBSTR(vLogRaw,  3, 2),                  
            SUBSTR(vLogRaw,  5, 2),                  
            SUBSTR(vLogRaw,  7, 2),                  
            SUBSTR(vLogRaw,  9, 2),                  
            SUBSTR(vLogRaw, 11, 2),                  
            CONV(SUBSTR(vLogRaw, 13, 2), 16, 10),    
            CONV(SUBSTR(vLogRaw, 15, 2), 16, 10),    
            vDoorStatusHex,                          
            CONV(SUBSTR(vLogRaw, 19, 2), 16, 10),    
            SUBSTR(vLogRaw, 21, 12),                 
            SUBSTR(vLogRaw, 21, 6),                  
            SUBSTR(vLogRaw, 27, 6),                  
            SUBSTR(vLogRaw, 33, 24),                 
            SUBSTR(vLogRaw, 57, 16)                  
        );

    END IF;

END
;;
DELIMITER ;
/*!50003 SET sql_mode              = @saved_sql_mode */ ;
/*!50003 SET character_set_client  = @saved_cs_client */ ;
/*!50003 SET character_set_results = @saved_cs_results */ ;
/*!50003 SET collation_connection  = @saved_col_connection */ ;
