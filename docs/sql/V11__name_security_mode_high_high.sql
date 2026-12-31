-- 보안 모드 4(HighHigh)의 이름 추가. routines.sql은 없는 함수만 만들므로 기존 DB에는 이 파일로 두 함수를 교체한다.
-- 데이터와 호출 시그니처는 바꾸지 않는다. GateControl 저장소의 docs/db/setup/16번 SQL과 같은 내용이라 한쪽만 적용하면 된다.
SET NAMES utf8mb4 COLLATE utf8mb4_general_ci;
-- 루틴에는 만든 세션의 sql_mode가 저장되므로 기존 정의와 같게 맞춘다.
SET @saved_sql_mode = @@sql_mode;
SET sql_mode = 'NO_AUTO_VALUE_ON_ZERO';

DELIMITER //

CREATE OR REPLACE FUNCTION `ufnc_get_security_mode`(vSecCode TINYINT UNSIGNED) RETURNS varchar(20) CHARSET utf8mb4 COLLATE utf8mb4_general_ci
    DETERMINISTIC
BEGIN
    RETURN IFNULL(ELT(vSecCode, 'LOW MODE', 'MIDDLE MODE', 'HIGH MODE', 'HIGHHIGH MODE'), CAST(vSecCode AS CHAR));
END
//

CREATE OR REPLACE FUNCTION `ufnc_DescSnd`(`iSndID` INT,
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
            FROM tb_data_snd
           WHERE SND_ID = iSndID 
             AND DTL_IP = sGateIP
           LIMIT 1
      ) A;

    RETURN TRIM(SEND_DESC);

END
//

DELIMITER ;

SET sql_mode = @saved_sql_mode;
