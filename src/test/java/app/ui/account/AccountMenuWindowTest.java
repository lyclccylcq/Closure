package app.ui.account;

import app.ui.PetWindow;
import app.ui.chat.WorkbenchWindow;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.scene.control.Label;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static app.ui.account.AccountFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="closure.nativeAccountMenuTest",matches="true")
class AccountMenuWindowTest {
    @Test void menuHasSeparateManagementAndQueriesAndTheyDoNotConstructAWorkbench() throws Exception {
        var service=new AccountFixtures();var spoken=new LinkedBlockingQueue<String>();var speech=AccountQueriesTest.speech(spoken,new LinkedBlockingQueue<>());var created=new AtomicInteger();
        PetWindow pet=edt(()->{
            var owner=PetWindow.startupSmokeWindow(()->{created.incrementAndGet();return WorkbenchWindow.startupSmokeWindow(speech);},service);
            var field=PetWindow.class.getDeclaredField("speechController");field.setAccessible(true);field.set(owner,speech);
            var character=(app.character.CharacterController)field(owner,"characterController");
            speech.setSpeechLifecycleListener(new app.service.SpeechLifecycleListener(){
                public void onSpeechStarted(){character.setTalking(true);}
                public void onSpeechFinished(){character.setTalking(false);}
            });
            owner.setVisible(true);return owner;
        });
        try {
            edt(()->{
                Component panel=(Component)field(pet,"petAnimationPanel");panel.dispatchEvent(new MouseEvent(panel,MouseEvent.MOUSE_PRESSED,System.currentTimeMillis(),0,80,80,pet.getX()+80,pet.getY()+80,1,true,MouseEvent.BUTTON3));
                var menu=(JPopupMenu)field(pet,"popupMenu");assertTrue(menu.isShowing());
                assertNotNull(named(menu,"account-management",JMenuItem.class));assertNotNull(named(menu,"account-queries",JMenu.class));
                assertFalse(named(menu,"account-management",JMenuItem.class) instanceof JMenu);snapshot(SwingUtilities.getWindowAncestor(menu),"pet-menu");
                menu.setVisible(false);named(menu,"account-management",JMenuItem.class).doClick();return null;
            });
            assertEquals(0,created.get());assertEquals(0,service.queries.get());assertNull(spoken.poll(100,TimeUnit.MILLISECONDS));
            var gate=new CompletableFuture<app.billing.BalanceReport>();service.responses.add(gate);
            edt(()->{for(Window window:Window.getWindows())if(window instanceof AccountManagerWindow)window.dispose();var menu=(JPopupMenu)field(pet,"popupMenu");named(menu,"account-costs",JMenuItem.class).doClick();assertFalse(named(menu,"account-costs",JMenuItem.class).isEnabled());return null;});
            var character=edt(()->(app.character.CharacterController)field(pet,"characterController"));
            await(()->character.state()==app.character.CharacterState.THINKING);gate.complete(service.report());
            String costs=spoken.poll(5,TimeUnit.SECONDS);assertNotNull(costs);assertTrue(costs.contains("0.1美元"));assertFalse(costs.contains("8.9"));assertEquals(0,created.get());
            await(()->character.state()==app.character.CharacterState.TALKING);
            edt(()->{var menu=(JPopupMenu)field(pet,"popupMenu");named(menu,"account-balance",JMenuItem.class).doClick();return null;});
            String balance=spoken.poll(5,TimeUnit.SECONDS);assertNotNull(balance);assertTrue(balance.contains("8.9美元"));assertFalse(balance.contains("0.1美元"));assertEquals(0,created.get());
            edt(()->{pet.openWorkbenchWindow();return null;});
            WorkbenchWindow workbench=edt(()->(WorkbenchWindow)field(pet,"workbenchWindow"));workbench.whenReady().get(12,TimeUnit.SECONDS);
            fx(()->{var root=((JFXPanel)workbench.getContentPane()).getScene().getRoot();assertNull(root.lookup("#workbench-toggle-balance"));assertNull(root.lookup("#workbench-balance-pane"));return null;});
            int beforeSettings=service.queries.get();
            fx(()->{var root=((JFXPanel)workbench.getContentPane()).getScene().getRoot();
                var model=root.lookup("#workbench-mascot");assertNull(model.getOnContextMenuRequested());
                var point=model.localToScreen(40,40);
                model.fireEvent(new javafx.scene.input.ContextMenuEvent(javafx.scene.input.ContextMenuEvent.CONTEXT_MENU_REQUESTED,40,40,point.getX(),point.getY(),false,new javafx.scene.input.PickResult(model,40,40)));
                var button=root.lookup("#workbench-settings");assertNotNull(button);
                var bounds=button.localToScene(button.getBoundsInLocal());
                assertTrue(bounds.getMinX()<30);assertTrue(root.getLayoutBounds().getMaxY()-bounds.getMaxY()<30);
                return null;});
            edt(()->{assertEquals(0,MenuSelectionManager.defaultManager().getSelectedPath().length);assertNull(settings());return null;});
            assertEquals(beforeSettings,service.queries.get());
            clickSettings(workbench);await(()->edt(()->settings()!=null));
            AccountManagerWindow settings=edt(AccountMenuWindowTest::settings);
            edt(()->{assertEquals(3,buttons(settings.getContentPane()));assertNull(named(settings,"account-admin-refresh",JButton.class));assertNull(named(settings,"account-overview",JButton.class));assertNull(named(settings,"account-costs",JButton.class));assertNull(named(settings,"account-balance",JButton.class));assertNotNull(named(settings,"account-sync",JButton.class));assertEquals("重置",named(settings,"account-admin-clear",JButton.class).getText());return null;});
            clickSettings(workbench);assertSame(settings,edt(AccountMenuWindowTest::settings));
            assertEquals(beforeSettings,service.queries.get());assertNull(spoken.poll(100,TimeUnit.MILLISECONDS));
            edt(()->{var input=named(settings,"account-admin-key",JPasswordField.class);
                assertEquals(0,input.getPassword().length);input.setText("synthetic-workbench-admin");
                named(settings,"account-admin-save",JButton.class).doClick();assertEquals(0,input.getPassword().length);return null;});
            await(()->edt(()->named(settings,"account-status",JLabel.class).getText().contains("已保存")));
            assertEquals(beforeSettings,service.queries.get());assertNull(spoken.poll(100,TimeUnit.MILLISECONDS));
            edt(()->{named(settings,"account-admin-clear",JButton.class).doClick();return null;});
            await(()->edt(()->named(settings,"account-status",JLabel.class).getText().contains("尚未配置")));
            edt(()->{named(settings,"account-admin-key",JPasswordField.class).setText("synthetic-workbench-restored");named(settings,"account-admin-save",JButton.class).doClick();return null;});
            await(()->edt(()->named(settings,"account-status",JLabel.class).getText().contains("已保存")));
            assertEquals(beforeSettings,service.queries.get());
            edt(()->{snapshot(settings,"workbench-settings");named(settings,"account-sync",JButton.class).doClick();return null;});
            BalanceSyncWindow funds=edt(()->{for(Window window:Window.getWindows())if(window instanceof BalanceSyncWindow found&&found.isShowing())return found;throw new AssertionError("Sync form missing");});
            edt(()->{named(funds,"account-funds-input",JTextField.class).setText("8.945");named(funds,"account-funds-sync",JButton.class).doClick();return null;});
            String synced=spoken.poll(5,TimeUnit.SECONDS);assertNotNull(synced);assertTrue(synced.contains("8.9美元"));
            await(()->edt(()->named(funds,"account-status",JLabel.class).getText().contains("已同步")));
            edt(()->{funds.dispose();return null;});
            var overviewGate=new CompletableFuture<app.billing.BalanceReport>();service.responses.add(overviewGate);
            int before=service.queries.get();
            clickModel(workbench);clickModel(workbench);
            await(()->service.queries.get()==before+1);
            edt(()->{assertFalse(named(settings,"account-sync",JButton.class).isEnabled());return null;});
            fx(()->{var model=((JFXPanel)workbench.getContentPane()).getScene().getRoot().lookup("#workbench-mascot");assertEquals(javafx.scene.Cursor.HAND,model.getCursor());assertTrue(model.getAccessibleText().contains("正在查询"));return null;});
            overviewGate.complete(service.report());
            String overview=spoken.poll(5,TimeUnit.SECONDS);assertNotNull(overview);assertTrue(overview.contains("0.1美元"));assertTrue(overview.contains("8.9美元"));
            await(()->fx(()->((Label)((JFXPanel)workbench.getContentPane()).getScene().getRoot().lookup("#workbench-pet-bubble")).getText().contains("8.9美元")));
            fx(()->{var root=((JFXPanel)workbench.getContentPane()).getScene().getRoot();
                assertNull(root.lookup("#workbench-account-title"));assertNull(root.lookup("#workbench-account-summary"));
                assertTrue(root.lookup("#workbench-pet-bubble").isVisible());return null;});
            await(()->fx(()->!((JFXPanel)workbench.getContentPane()).getScene().getRoot().lookup("#workbench-mascot").getAccessibleText().contains("正在查询")));
            service.responses.add(CompletableFuture.failedFuture(new app.billing.BalanceException("missing",app.billing.BalanceException.Action.CONFIGURE_OPENAI_ADMIN)));
            clickModel(workbench);
            await(()->fx(()->((Label)((JFXPanel)workbench.getContentPane()).getScene().getRoot().lookup("#workbench-pet-bubble")).getText().contains("设置／管理")));
            var late=new CompletableFuture<app.billing.BalanceReport>() { public boolean cancel(boolean value) { return false; } };
            service.responses.add(late);int baseline=service.queries.get();
            clickModel(workbench);await(()->service.queries.get()==baseline+1);
            edt(()->{workbench.setVisible(false);return null;});await(pet::isVisible);assertFalse(edt(settings::isDisplayable));
            late.complete(service.report());edt(()->null);
            edt(()->{pet.openWorkbenchWindow();return null;});await(()->!pet.isVisible());
            clickSettings(workbench);await(()->edt(()->settings()!=null));
            AccountManagerWindow reopened=edt(AccountMenuWindowTest::settings);assertNotSame(settings,reopened);
            await(()->edt(()->named(reopened,"account-status",JLabel.class).getText().contains("已保存")));
            edt(()->{assertEquals(Boolean.TRUE,named(reopened,"account-admin-key",JPasswordField.class).getClientProperty("closure.adminKeyMasked"));return null;});
            edt(()->{assertEquals(0,named(reopened,"account-admin-key",JPasswordField.class).getPassword().length);return null;});
            await(()->fx(()->!((JFXPanel)workbench.getContentPane()).getScene().getRoot().lookup("#workbench-mascot").getAccessibleText().contains("正在查询")));
            fx(()->{var model=((JFXPanel)workbench.getContentPane()).getScene().getRoot().lookup("#workbench-mascot");
                model.fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED,"","",javafx.scene.input.KeyCode.ENTER,false,false,false,false));return null;});
            await(()->service.queries.get()==baseline+2);
            edt(()->{workbench.setVisible(false);return null;});assertEquals(0,service.closes.get());
            System.out.println("CLOSURE_ACCOUNT_MENU_NATIVE_PASS siblingEntries=true desktopMenu=true noWorkbenchForAccounts=true noAutomaticQuery=true separateReports=true sharedSpeech=true thinkingTalking=true textAndSpeech=true keyboardQuery=true duplicateClickGuard=true noModelContextMenu=true settings=true normalCursorWhilePending=true settingsSaveClear=true settingsMasked=true syncOnly=true settingsNoPrefill=true settingsSync=true canceledQueryReopens=true actionableErrors=true");
        }finally{edt(()->{pet.dispose();return null;});speech.close();}
        assertEquals(1,service.closes.get());
    }
    private static AccountManagerWindow settings() {
        for(Window window:Window.getWindows())if(window instanceof AccountManagerWindow found&&found.isShowing()&&"workbench-settings-window".equals(found.getName()))return found;
        return null;
    }
    private static void clickSettings(WorkbenchWindow window)throws Exception {
        fx(()->{((javafx.scene.control.Button)((JFXPanel)window.getContentPane()).getScene().getRoot().lookup("#workbench-settings")).fire();return null;});
    }
    private static void clickModel(WorkbenchWindow window)throws Exception {
        fx(()->{var node=((JFXPanel)window.getContentPane()).getScene().getRoot().lookup("#workbench-mascot");
            node.fireEvent(new javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_CLICKED,50,60,50,60,
                javafx.scene.input.MouseButton.PRIMARY,1,false,false,false,false,false,false,false,false,false,true,new javafx.scene.input.PickResult(node,50,60)));return null;});
    }
    private static Object field(Object target,String name)throws Exception{var field=target.getClass().getDeclaredField(name);field.setAccessible(true);return field.get(target);}
    private static <T>T fx(Callable<T> action)throws Exception{var task=new FutureTask<>(action);Platform.runLater(task);return task.get(12,TimeUnit.SECONDS);}    private static int buttons(Container parent) {int count=0;for(Component c:parent.getComponents()){if(c instanceof JButton)count++;if(c instanceof Container nested)count+=buttons(nested);}return count;}

}
