package cn.czzu.mica;

import static org.junit.Assert.*;
import org.junit.Test;
import java.util.Map;

public class ActionErrorsTest {
    @Test public void codeOnlyResponsesNeverSerializeDiagnostics() {
        for (ActionErrors.Code code : ActionErrors.Code.values()) {
            Throwable error = new ActionErrors.Failure(code,"SECRET https://private.example/ C:\\private",new Exception("SECRET"));
            assertEquals(Map.of("version",1,"code",code.name()),ActionErrors.encode(error));
            assertEquals(code,ActionErrors.classify(new Exception("changed wrapper",error)));
        }
    }
    @Test public void validatorsKeepTheirExceptionTypeAndTypedCause() {
        assertEquals(ActionErrors.Code.INVALID_INPUT,ActionErrors.classify(assertThrows(IllegalArgumentException.class,
            () -> BackupStore.checkPassphrase("short"))));
        assertEquals(ActionErrors.Code.CAPACITY_EXCEEDED,ActionErrors.classify(assertThrows(IllegalArgumentException.class,
            () -> BackupStore.checkSize(BackupStore.MAX_BACKUP_BYTES+1,true))));
        BackupStore.Selection selection = new BackupStore.Selection();
        assertEquals(ActionErrors.Code.STALE_DOCUMENT,ActionErrors.classify(assertThrows(IllegalStateException.class,
            () -> selection.take("expired",false,100))));
    }
    @Test public void wrongBackupPasswordIsTypedAndRetryStillWorks() throws Exception {
        String raw = BackupCrypto.encrypt("{\"format\":\"mica-backup-v2\",\"exported\":100}","synthetic-password");
        assertEquals(ActionErrors.Code.DECRYPT_FAILED,ActionErrors.classify(assertThrows(IllegalArgumentException.class,
            () -> BackupStore.parseBackup(raw,"synthetic-wrong-password"))));
        assertTrue(BackupStore.parseBackup(raw,"synthetic-password").get("encrypted").getAsBoolean());
    }
    @Test public void legacyAndSystemErrorsRemainSafeAndCyclesTerminate() {
        String[] messages={"回滚失败","ENOSPC","密码本已锁定","口令错误","NETWORK_BLOCKED","列表已更新",
            "文件超过上限","timeout","EACCES","Android bridge unavailable","ECONNRESET","写入失败","格式无效","opaque"};
        ActionErrors.Code[] codes={ActionErrors.Code.ROLLBACK_FAILED,ActionErrors.Code.DISK_FULL,ActionErrors.Code.VAULT_LOCKED,
            ActionErrors.Code.DECRYPT_FAILED,ActionErrors.Code.NETWORK_BLOCKED,ActionErrors.Code.STALE_DOCUMENT,
            ActionErrors.Code.CAPACITY_EXCEEDED,ActionErrors.Code.TIMEOUT,ActionErrors.Code.PERMISSION_DENIED,
            ActionErrors.Code.BRIDGE_UNAVAILABLE,ActionErrors.Code.NETWORK_FAILED,ActionErrors.Code.SAVE_FAILED,
            ActionErrors.Code.INVALID_INPUT,ActionErrors.Code.OPERATION_FAILED};
        for (int i=0;i<messages.length;i++) assertEquals(codes[i],ActionErrors.classify(new Exception(messages[i])));
        assertEquals(ActionErrors.Code.TIMEOUT,ActionErrors.classify(new java.net.SocketTimeoutException("SECRET")));
        assertEquals(ActionErrors.Code.NETWORK_FAILED,ActionErrors.classify(new java.net.UnknownHostException("SECRET")));
        assertEquals(ActionErrors.Code.PERMISSION_DENIED,ActionErrors.classify(new SecurityException("SECRET")));
        assertEquals(ActionErrors.Code.TIMEOUT,ActionErrors.classify(new java.net.SocketTimeoutException("SECRET https://private.invalid/provider")));
        assertEquals(ActionErrors.Code.NETWORK_FAILED,ActionErrors.classify(new java.net.UnknownHostException("invalid provider")));
        assertEquals(ActionErrors.Code.PERMISSION_DENIED,ActionErrors.classify(new SecurityException("invalid path")));
        assertEquals(ActionErrors.Code.NETWORK_BLOCKED,ActionErrors.classify(new java.net.UnknownHostException(NetworkGuard.BLOCKED)));
        Throwable first=new Exception("opaque"), second=new Exception("opaque",first); first.initCause(second);
        assertEquals(ActionErrors.Code.OPERATION_FAILED,ActionErrors.classify(first));
    }
}
