package dev.expertpvp.replay.independent.p4;

import dev.expertpvp.appearance.*;
import dev.expertpvp.config.ClientConfig;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Pure wizard decisions are separate from the still-required actual safe-main-menu bootstrap/audio/UI evidence. */
final class IndependentP4FirstRunTest {
    @Test void first01_08_onlyFreshSafeMainMenuCanOfferAutomaticWizard() {
        var fresh=AppearanceState.defaults();
        assertTrue(FirstRunCoordinator.shouldOffer(fresh,false,true));
        assertFalse(FirstRunCoordinator.shouldOffer(fresh,false,false));
        assertFalse(FirstRunCoordinator.shouldOffer(fresh,true,true));
        assertFalse(FirstRunCoordinator.shouldOffer(FirstRunCoordinator.upgradedLegacy(fresh),false,true));
    }

    @Test void first02_skipKeepsNewCollectorsOffEvenAfterDraftOptIn() {
        var old=new ClientConfig();old.accent=0x123456;old.widgets.get("cps").enabled=true;
        var session=FirstRunCoordinator.begin(AppearanceState.defaults(),old,false,false,false);
        session.analytics(true);session.recording(true);
        var result=session.skip();
        assertFalse(result.analyticsEnabled());assertFalse(result.recordingEnabled());assertTrue(result.skipped());
        assertTrue(result.appearance().onboarding().skipped());
        assertFalse(FirstRunCoordinator.shouldOffer(result.appearance(),false,true));
        assertEquals(0x123456,result.config().accent);assertTrue(result.config().widgets.get("cps").enabled);
    }

    @Test void first03_04_independentModuleConsentIsPreservedExactlyOnApply() {
        for(boolean recording:new boolean[]{false,true}){
            var session=FirstRunCoordinator.begin(AppearanceState.defaults(),new ClientConfig(),false,false,false);
            session.analytics(!recording);session.recording(recording);
            var result=session.apply();
            assertEquals(!recording,result.analyticsEnabled());assertEquals(recording,result.recordingEnabled());
            assertTrue(result.completed());assertTrue(result.appearance().onboarding().completed());
        }
    }

    @Test void first06_dragChangesOnlyOwnedDemoDraftUntilApplyAndResultCopiesRemainIsolated() {
        var old=new ClientConfig();double x=old.widgets.get("health").x,y=old.widgets.get("health").y;
        var session=FirstRunCoordinator.begin(AppearanceState.defaults(),old,false,false,false);
        session.dragDemo("health",.375,-.25);
        assertEquals(x,old.widgets.get("health").x);assertEquals(y,old.widgets.get("health").y);
        assertEquals(.375,session.draft().widgets.get("health").x);assertEquals(-.25,session.draft().widgets.get("health").y);
        var applied=session.apply();var exposed=applied.config();exposed.widgets.get("health").x=.9;
        assertEquals(.375,applied.config().widgets.get("health").x);
        assertEquals(x,session.skip().config().widgets.get("health").x);
    }

    @Test void first09_repeatSkipPreservesExistingValuesAndConsentWithoutReset() {
        var appearance=AppearanceState.defaults().withOnboarding(new AppearanceState.Onboarding(1,true,false,false,true));
        var old=new ClientConfig();old.theme=ClientConfig.Theme.CLASSIC;old.accent=0x987654;
        var session=FirstRunCoordinator.begin(appearance,old,true,false,true);
        session.analytics(false);session.recording(true);session.draft().accent=0x112233;
        var skipped=session.skip();
        assertEquals(appearance,skipped.appearance());assertTrue(skipped.analyticsEnabled());assertFalse(skipped.recordingEnabled());
        assertEquals(ClientConfig.Theme.CLASSIC,skipped.config().theme);assertEquals(0x987654,skipped.config().accent);
    }
}
