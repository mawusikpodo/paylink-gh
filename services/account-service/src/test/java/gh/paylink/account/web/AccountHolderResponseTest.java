package gh.paylink.account.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AccountHolderResponseTest {

    @Test
    void showsTheFirstNameAndTheLastInitial() {
        assertThat(AccountHolderResponse.mask("Ama Mensah")).isEqualTo("Ama M.");
        assertThat(AccountHolderResponse.mask("Kwame  Nkrumah  Boateng")).isEqualTo("Kwame B.");
        assertThat(AccountHolderResponse.mask("Efua Quarshie-Danquah")).isEqualTo("Efua Q.");
        assertThat(AccountHolderResponse.mask("  esi badu ")).isEqualTo("esi B.");
    }

    @Test
    void aSingleNameIsShownAsItIs() {
        assertThat(AccountHolderResponse.mask("Akosua")).isEqualTo("Akosua");
    }
}
