package app.ui.account;

import app.billing.AdminKeyState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import javax.swing.*;
import java.util.concurrent.CompletableFuture;
import static app.ui.account.AccountFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="closure.nativeAccountManagerTest",matches="true")
class AccountManagerWindowTest {
    @Test void managementOnlySavesAndClearsCredentialsWithoutQueryingOrSpeechAndIgnoresStaleState() throws Exception {
        var service=new AccountFixtures(); var stale=new CompletableFuture<AdminKeyState>() { public boolean cancel(boolean interrupt) { return false; } };service.stateGate=stale;
        AccountManagerWindow window=edt(()->{ var dialog=new AccountManagerWindow(null,service,()->{});dialog.setVisible(true);return dialog; });
        try {
            edt(()->{
                assertEquals(2,buttons(window.getContentPane()));assertNull(named(window,"account-admin-refresh",JButton.class));assertEquals("重置",named(window,"account-admin-clear",JButton.class).getText());
                assertNull(named(window,"account-funds-input",JTextField.class));assertNull(named(window,"account-balance-refresh",JButton.class));
                JPasswordField input=named(window,"account-admin-key",JPasswordField.class);JButton save=named(window,"account-admin-save",JButton.class);
                assertFalse(save.isEnabled());input.postActionEvent();assertEquals(0,service.saves.get());
                input.setText("synthetic-admin-only");assertTrue(save.isEnabled());save.doClick();assertEquals(0,input.getPassword().length);assertFalse(save.isEnabled());return null;
            });
            await(()->edt(()->named(window,"account-status",JLabel.class).getText().contains("已保存")));
            stale.complete(AdminKeyState.MISSING);edt(()->null);
            edt(()->{ assertTrue(named(window,"account-status",JLabel.class).getText().contains("已保存"));
                assertEquals(AdminKeyState.SAVED,named(window,"account-admin-key",JPasswordField.class).getClientProperty("closure.adminKeyState"));
                assertTrue(named(window,"account-admin-key",JPasswordField.class).getAccessibleContext().getAccessibleDescription().contains("已隐藏"));assertEquals(Boolean.TRUE,named(window,"account-admin-key",JPasswordField.class).getClientProperty("closure.adminKeyMasked"));
                named(window,"account-admin-key",JPasswordField.class).postActionEvent();assertEquals(1,service.saves.get());snapshot(window,"account-management-saved");return null; });
            assertEquals(0,service.queries.get());assertEquals(1,service.saves.get());
            edt(()->{named(window,"account-admin-key",JPasswordField.class).setText("synthetic-replacement");named(window,"account-admin-save",JButton.class).doClick();return null;});
            await(()->edt(()->Boolean.TRUE.equals(named(window,"account-admin-key",JPasswordField.class).getClientProperty("closure.adminKeyMasked"))));
            assertEquals("synthetic-replacement",service.key);assertEquals(2,service.saves.get());
        } finally { edt(()->{window.dispose();return null;}); }
        assertEquals(0,service.closes.get(),"Closing settings must not close the pet's shared connection");
        AccountManagerWindow reopened=edt(()->{ var dialog=new AccountManagerWindow(null,service,()->{});dialog.setVisible(true);return dialog; });
        try {
            await(()->edt(()->named(reopened,"account-status",JLabel.class).getText().contains("已保存")));
            edt(()->{assertEquals(0,named(reopened,"account-admin-key",JPasswordField.class).getPassword().length);named(reopened,"account-admin-clear",JButton.class).doClick();return null;});
            await(()->edt(()->named(reopened,"account-status",JLabel.class).getText().contains("尚未配置")));assertNull(service.key);assertEquals(0,service.queries.get());
            edt(()->{assertEquals(AdminKeyState.MISSING,named(reopened,"account-admin-key",JPasswordField.class).getClientProperty("closure.adminKeyState"));assertEquals(Boolean.FALSE,named(reopened,"account-admin-key",JPasswordField.class).getClientProperty("closure.adminKeyMasked"));return null;});
        } finally {edt(()->{reopened.dispose();return null;});}
        service.saveGate=CompletableFuture.failedFuture(new IllegalStateException("synthetic failure"));
        var failed=edt(()->{var dialog=new AccountManagerWindow(null,service,()->{});dialog.setVisible(true);return dialog;});
        try {
            edt(()->{named(failed,"account-admin-key",JPasswordField.class).setText("synthetic-failure");named(failed,"account-admin-save",JButton.class).doClick();return null;});
            await(()->edt(()->named(failed,"account-status",JLabel.class).getText().contains("稍后")));
            edt(()->{assertEquals(0,named(failed,"account-admin-key",JPasswordField.class).getPassword().length);return null;});
        }finally{edt(()->{failed.dispose();return null;});}
        service.key="synthetic-retry-existing";
        service.stateGate=CompletableFuture.failedFuture(new app.billing.BalanceException("钥匙串暂时无法读取，请解锁后重试。",app.billing.BalanceException.Action.ACCESS_OPENAI_ADMIN));
        var locked=edt(()->{var dialog=new AccountManagerWindow(null,service,()->{});dialog.setVisible(true);return dialog;});
        try {
            await(()->edt(()->named(locked,"account-status",JLabel.class).getText().contains("钥匙串")));
            edt(()->{assertEquals(0,named(locked,"account-admin-key",JPasswordField.class).getPassword().length);locked.refreshSavedState();return null;});
            await(()->edt(()->named(locked,"account-status",JLabel.class).getText().contains("已保存")));
            assertEquals("synthetic-retry-existing",service.key);assertEquals(0,service.queries.get());
            edt(()->{snapshot(locked,"account-management-saved");return null;});
        }finally{edt(()->{locked.dispose();return null;});}
        System.out.println("CLOSURE_ACCOUNT_MANAGER_NATIVE_PASS separate=true noQuery=true noSpeech=true noPrefill=true saved=true savedMasked=true twoButtons=true clear=true blankGuard=true staleState=true safeFailure=true accessRetry=true");
    }    private static int buttons(java.awt.Container parent) {int count=0;for(java.awt.Component c:parent.getComponents()){if(c instanceof JButton)count++;if(c instanceof java.awt.Container nested)count+=buttons(nested);}return count;}

}
