package com.example.drinkshop.exception;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import java.util.Map;

/** 統一將例外轉成 HTTP 狀態碼與 {success:false, message:提示}，前端即可顯示一致的訊息。 */
@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);
    private ResponseEntity<?> error(int status, String message) {
        return ResponseEntity.status(status).body(Map.of("success", false, "message", message));
    }
    @ExceptionHandler(ApiException.class)
    ResponseEntity<?> business(ApiException ex) { return error(ex.status.value(), ex.getMessage()); }
    private static final String INVALID = "請檢查必填欄位、選項值及數量格式";

    /** 欄位驗證沒過：回傳那個欄位自己的提示（例如「用量最多小數 2 位」），讓使用者知道是哪裡沒填對。 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<?> invalidField(MethodArgumentNotValidException ex) {
        var field = ex.getBindingResult().getFieldError();
        if (field != null && ours(field.getDefaultMessage())) return error(400, field.getDefaultMessage());
        var global = ex.getBindingResult().getGlobalError();
        return error(400, global != null && ours(global.getDefaultMessage()) ? global.getDefaultMessage() : INVALID);
    }

    /** 只轉出我們自己寫的中文提示；沒寫的會是英文預設（例如 must not be null），就改用通用提示。 */
    private static boolean ours(String message) {
        return message != null && message.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN);
    }

    /** JSON 讀不進來：多了後端不認得的欄位（通常是前後端版本不一致）、或數字格式不對，說出是哪個欄位。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<?> unreadable(HttpMessageNotReadableException ex) {
        Throwable cause = ex.getCause();
        if (cause instanceof com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException u) {
            log.warn("Unknown JSON property: {}", u.getPropertyName());
            return error(400, "後端不認得欄位「" + u.getPropertyName() + "」，請確認後端已更新並重新啟動");
        }
        if (cause instanceof com.fasterxml.jackson.databind.exc.MismatchedInputException m && !m.getPath().isEmpty()) {
            String name = m.getPath().get(m.getPath().size() - 1).getFieldName();
            if (name != null) return error(400, "欄位「" + name + "」的格式不對");
        }
        return error(400, INVALID);
    }

    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    ResponseEntity<?> invalid(Exception ex) { return error(400, INVALID); }
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<?> oversized(Exception ex) { return error(413, "照片不可超過 5 MB"); }
    @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
    ResponseEntity<?> missing(Exception ex) { return error(404, "找不到此 API"); }
    @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
    ResponseEntity<?> method(Exception ex) { return error(405, "此 API 不支援這個 HTTP 方法"); }
    @ExceptionHandler({DataIntegrityViolationException.class, TransientDataAccessException.class})
    ResponseEntity<?> database(Exception ex) {
        log.warn("Database constraint/concurrency conflict: {}", ex.getClass().getSimpleName());
        return error(409, "資料已變更或不符合限制，請重新查詢後再試");
    }
    // 未預期錯誤的細節留在後端日誌，回應只給通用提示，不把 SQL 或內部堆疊傳給前端。
    @ExceptionHandler(Exception.class)
    ResponseEntity<?> unexpected(Exception ex) {
        log.error("Unexpected POS request failure", ex);
        return error(500, "系統暫時無法處理，請稍後重試");
    }
}
