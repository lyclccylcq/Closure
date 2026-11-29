package app.ui.account;

import app.character.CharacterActivityListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import javax.swing.*;
import java.util.ArrayList;
import static app.ui.account.AccountFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="closure.nativeAccountFundsTest",matches="true")
class AccountFundsWindowTest {
    @Test void fundingHasItsOwnWindowValidatesAmountsAndNeverContainsCredentialControls() throws Exception {
        var service=new AccountFixtures();var bubbles=new ArrayList<String>();
        var queries=edt(()->new AccountQueries(service,()->null,CharacterActivityListener.NONE,bubbles::add,value->{}));
        var window=edt(()->{var dialog=new BalanceSyncWindow(null,queries);dialog.setVisible(true);return dialog;});
        try {
            edt(()->{
                assertNull(named(window,"account-admin-key",JPasswordField.class));
                var input=named(window,"account-funds-input",JTextField.class);var sync=named(window,"account-funds-sync",JButton.class);
                assertFalse(sync.isEnabled());input.setText("-2");sync.doClick();assertEquals(0,service.queries.get());
                assertTrue(named(window,"account-status",JLabel.class).getText().contains("有效"));
                input.setText("10.25");sync.doClick();assertFalse(sync.isEnabled());return null;
            });
            await(()->edt(()->named(window,"account-status",JLabel.class).getText().contains("已同步")));
            assertEquals(new java.math.BigDecimal("10.25"),service.funds);assertTrue(bubbles.getLast().contains("10.3美元"));
            edt(()->{assertTrue(named(window,"account-funds-input",JTextField.class).getText().isEmpty());snapshot(window,"account-sync");return null;});
            assertEquals(0,service.saves.get());assertEquals(0,service.clears.get());
            System.out.println("CLOSURE_ACCOUNT_FUNDS_NATIVE_PASS separate=true noCredentials=true validAmount=true roundedSpeech=true synced=true");
        }finally{edt(()->{window.dispose();queries.close();return null;});}
    }
}
