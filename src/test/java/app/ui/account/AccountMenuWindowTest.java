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
            edt(()->{assertFalse(pet.isVisible());var method=PetWindow.class.getDeclaredMethod("showWorkbenchPetMenu",int.class,int.class);method.setAccessible(true);method.invoke(pet,workbench.getX()+180,workbench.getY()+130);
                var menu=(JPopupMenu)field(pet,"workbenchAccountMenu");assertTrue(menu.isShowing());
                assertNotNull(named(menu,"account-overview",JMenuItem.class));assertNotNull(named(menu,"account-management",JMenuItem.class));
                assertEquals(6,menu.getComponentCount());
                for(var entry:menu.getComponents())if(entry instanceof JMenuItem item)assertFalse(item.getText().matches(".*(动作|通讯|下线|提醒|桌面).*"));
                menu.setVisible(false);return null;});
            var overviewGate=new CompletableFuture<app.billing.BalanceReport>();service.responses.add(overviewGate);
            int before=service.queries.get();
            fx(()->{var mascot=((JFXPanel)workbench.getContentPane()).getScene().getRoot().lookup("#workbench-mascot");
                for(int click=0;click<2;click++)mascot.fireEvent(new javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_CLICKED,
                    50,60,50,60,javafx.scene.input.MouseButton.PRIMARY,1,false,false,false,false,false,false,false,false,false,true,new javafx.scene.input.PickResult(mascot,50,60)));
                return null;});
            await(()->service.queries.get()==before+1);edt(()->null);assertEquals(before+1,service.queries.get());
            overviewGate.complete(service.report());
            String overview=spoken.poll(5,TimeUnit.SECONDS);assertNotNull(overview);assertTrue(overview.contains("0.1美元"));assertTrue(overview.contains("8.9美元"));
            await(()->fx(()->((javafx.scene.image.ImageView)((JFXPanel)workbench.getContentPane()).getScene().getRoot().lookup("#workbench-mascot")).getCursor()==javafx.scene.Cursor.HAND));
            fx(()->{var root=((JFXPanel)workbench.getContentPane()).getScene().getRoot();
                assertNull(root.lookup("#workbench-account-title"));assertNull(root.lookup("#workbench-account-summary"));
                assertFalse(root.lookup("#workbench-pet-bubble").isVisible());return null;});
            service.responses.add(CompletableFuture.failedFuture(new app.billing.BalanceException("missing",app.billing.BalanceException.Action.CONFIGURE_OPENAI_ADMIN)));
            clickModel(workbench);
            await(()->fx(()->((Label)((JFXPanel)workbench.getContentPane()).getScene().getRoot().lookup("#workbench-pet-bubble")).isVisible()
                &&((Label)((JFXPanel)workbench.getContentPane()).getScene().getRoot().lookup("#workbench-pet-bubble")).getText().contains("账户管理")));
            var late=new CompletableFuture<app.billing.BalanceReport>() { public boolean cancel(boolean value) { return false; } };
            service.responses.add(late);int baseline=service.queries.get();
            edt(()->{named((JPopupMenu)field(pet,"workbenchAccountMenu"),"account-costs",JMenuItem.class).doClick();return null;});await(()->service.queries.get()==baseline+1);
            edt(()->{workbench.setVisible(false);return null;});await(pet::isVisible);late.complete(service.report());edt(()->null);
            edt(()->{pet.openWorkbenchWindow();return null;});await(()->!pet.isVisible());
            await(()->fx(()->((javafx.scene.image.ImageView)((JFXPanel)workbench.getContentPane()).getScene().getRoot().lookup("#workbench-mascot")).getCursor()==javafx.scene.Cursor.HAND));
            clickModel(workbench);await(()->service.queries.get()==baseline+2);
            edt(()->{workbench.setVisible(false);return null;});assertEquals(0,service.closes.get());

            System.out.println("CLOSURE_ACCOUNT_MENU_NATIVE_PASS siblingEntries=true modelMenu=true noWorkbenchForAccounts=true noAutomaticQuery=true separateReports=true sharedSpeech=true thinkingTalking=true dockedMenu=true workbenchClean=true combinedOverview=true duplicateClickGuard=true accountOnlyMenu=true canceledQueryReopens=true voiceOnly=true actionableErrors=true");
        }finally{edt(()->{pet.dispose();return null;});speech.close();}
        assertEquals(1,service.closes.get());
    }
    private static void clickModel(WorkbenchWindow window)throws Exception {
        fx(()->{var node=((JFXPanel)window.getContentPane()).getScene().getRoot().lookup("#workbench-mascot");
            node.fireEvent(new javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_CLICKED,50,60,50,60,
                javafx.scene.input.MouseButton.PRIMARY,1,false,false,false,false,false,false,false,false,false,true,new javafx.scene.input.PickResult(node,50,60)));return null;});
    }
    private static Object field(Object target,String name)throws Exception{var field=target.getClass().getDeclaredField(name);field.setAccessible(true);return field.get(target);}
    private static <T>T fx(Callable<T> action)throws Exception{var task=new FutureTask<>(action);Platform.runLater(task);return task.get(12,TimeUnit.SECONDS);}
}
