package app.ui.chat;

import app.billing.OpenAiFundsFixture;
import app.ui.account.AccountManagerWindow;
import javax.swing.*;
import java.awt.*;
import java.nio.file.Path;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Disposable process; only random test-only keychain namespaces and synthetic credentials. */
public final class PersistentAdminRestartProbe {
    public static void main(String[] args) {
        int exit=0;
        try { exercise(args); } catch(Throwable error) { error.printStackTrace();exit=1; }
        System.exit(exit);
    }
    private static void exercise(String[] args)throws Exception {
        if(args.length!=3||!(args[0].equals("save")||args[0].equals("restore")))throw new IllegalArgumentException("Synthetic restart modes only");
        try(var fixture=new OpenAiFundsFixture(Path.of(args[2],"synthetic-restart-funds.json"));var balances=fixture.keychainService(args[1])) {
            var window=edt(()->{var dialog=new AccountManagerWindow(null,balances,()->{});dialog.setVisible(true);return dialog;});
            try {
                if(args[0].equals("save")) {
                    await(()->named(window,"account-status",JLabel.class).getText().contains("尚未配置"));
                    edt(()->{named(window,"account-admin-key",JPasswordField.class).setText("synthetic-admin-restart-only");named(window,"account-admin-save",JButton.class).doClick();assertEquals(0,named(window,"account-admin-key",JPasswordField.class).getPassword().length);return null;});
                }
                await(()->named(window,"account-status",JLabel.class).getText().contains("已保存"));
                assertTrue(fixture.requests().isEmpty(),"Opening/saving settings must not query the account");
                edt(()->{
                    var input=named(window,"account-admin-key",JPasswordField.class);var save=named(window,"account-admin-save",JButton.class);
                    assertEquals(0,input.getPassword().length);assertFalse(save.isEnabled());
                    assertEquals(app.billing.AdminKeyState.SAVED,input.getClientProperty("closure.adminKeyState"));
                    assertEquals(Boolean.TRUE,input.getClientProperty("closure.adminKeyMasked"));
                    assertTrue(input.getAccessibleContext().getAccessibleDescription().contains("已隐藏"));
                    input.setText("synthetic-replacement-check");assertTrue(save.isEnabled());input.setText("");input.postActionEvent();assertFalse(save.isEnabled());return null;
                });
                var report=balances.query().get(6,TimeUnit.SECONDS);assertTrue(report.costSpeechText().contains("1.2美元"));
                assertFalse(fixture.requests().isEmpty());
                assertTrue(fixture.requests().stream().allMatch(request->request.headers().firstValue("Authorization").orElse("").equals("Bearer synthetic-admin-restart-only")));
                if(args[0].equals("restore")) {
                    edt(()->{named(window,"account-admin-clear",JButton.class).doClick();return null;});
                    await(()->named(window,"account-status",JLabel.class).getText().contains("尚未配置"));
                    assertThrows(ExecutionException.class,()->balances.query().get(6,TimeUnit.SECONDS));
                }
            }finally{edt(()->{window.dispose();return null;});}
        }
        System.out.println("CLOSURE_ADMIN_RESTART_CHILD_PASS mode="+args[0]);
    }
    private static <T>T edt(Callable<T> action)throws Exception{var task=new FutureTask<>(action);SwingUtilities.invokeAndWait(task);return task.get(12,TimeUnit.SECONDS);}
    private static <T extends Component>T named(Container root,String name,Class<T> type){for(Component child:root.getComponents()){if(name.equals(child.getName()))return type.cast(child);if(child instanceof Container nested){T value=named(nested,name,type);if(value!=null)return value;}}return null;}
    private static void await(Callable<Boolean> check)throws Exception{long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);while(System.nanoTime()<until){if(edt(check))return;Thread.sleep(20);}fail("Timed out waiting for independent account settings");}
}
