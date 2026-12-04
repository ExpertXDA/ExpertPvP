package dev.expertpvp.appearance;

import dev.expertpvp.config.*;
import java.util.*;

/** Pure wizard transaction. Runtime collectors can change only in the caller's Apply callback. */
public final class FirstRunCoordinator {
    public static final int VERSION=1;
    private FirstRunCoordinator(){}
    public static boolean shouldOffer(AppearanceState state,boolean legacyConfigExisted,boolean safeMainMenu){var o=state.onboarding();return safeMainMenu&&!legacyConfigExisted&&!o.legacyUser()&&!o.completed()&&!o.skipped()&&!o.later()&&o.version()<VERSION;}
    public static AppearanceState upgradedLegacy(AppearanceState state){var o=state.onboarding();return state.withOnboarding(new AppearanceState.Onboarding(o.version(),o.completed(),o.skipped(),o.later(),true));}
    public static Session begin(AppearanceState appearance,ClientConfig legacy,boolean analyticsEnabled,boolean recordingEnabled,boolean repeat){return new Session(appearance,legacy,analyticsEnabled,recordingEnabled,repeat);}
    public static Session begin(AppearanceState appearance,ClientConfig legacy,boolean analyticsEnabled,boolean recordingEnabled,boolean repeat,ReviewDraft seed){Objects.requireNonNull(seed);var session=new Session(appearance.withReviewOptions(seed.layout()),legacy,analyticsEnabled,recordingEnabled,repeat);session.initialReview=seed;session.review=seed;return session;}
    public record ReviewDraft(AppearanceState.ReviewOptions layout,boolean autoOpenReview,String retentionPolicy){public ReviewDraft{Objects.requireNonNull(layout);if(!Set.of("DELETE_AFTER_REVIEW","KEEP_TEMP").contains(retentionPolicy))throw new IllegalArgumentException("Неизвестная политика хранения");}}
    public record Result(ClientConfig config,AppearanceState appearance,boolean analyticsEnabled,boolean recordingEnabled,boolean completed,boolean skipped,boolean later,boolean repeat,boolean autoOpenReview,String retentionPolicy){public Result{config=ConfigManager.copy(config);}@Override public ClientConfig config(){return ConfigManager.copy(config);}}
    public static final class Session {
        private final AppearanceState initialAppearance;private final ClientConfig initialConfig;private final boolean initialAnalytics,initialRecording,repeat;
        private AppearanceState appearance;private ClientConfig config;private boolean analytics,recording;private ReviewDraft initialReview,review;
        private Session(AppearanceState appearance,ClientConfig legacy,boolean analytics,boolean recording,boolean repeat){initialAppearance=appearance;this.appearance=appearance;initialConfig=ConfigManager.copy(legacy);config=ConfigManager.copy(legacy);initialAnalytics=analytics;initialRecording=recording;this.repeat=repeat;this.analytics=repeat&&analytics;this.recording=repeat&&recording;initialReview=new ReviewDraft(appearance.reviewOptions(),false,"DELETE_AFTER_REVIEW");review=initialReview;}
        public ClientConfig draft(){return config;}public AppearanceState appearance(){return appearance;}public boolean analytics(){return analytics;}public boolean recording(){return recording;}public boolean repeat(){return repeat;}public boolean autoOpenReview(){return review.autoOpenReview();}public List<String> reviewCards(){return appearance.reviewOptions().cards().stream().filter(AppearanceState.Card::visible).map(AppearanceState.Card::id).toList();}public String retentionPolicy(){return review.retentionPolicy();}
        public void appearance(AppearanceState value){appearance=Objects.requireNonNull(value);}public void analytics(boolean value){analytics=value;}public void recording(boolean value){recording=value;}public void autoOpenReview(boolean value){review=new ReviewDraft(appearance.reviewOptions(),value,review.retentionPolicy());}public void retentionPolicy(String value){review=new ReviewDraft(appearance.reviewOptions(),review.autoOpenReview(),value);}
        public void dragDemo(String widget,double x,double y){var w=config.widgets.get(widget);if(w==null||!Double.isFinite(x)||!Double.isFinite(y))throw new IllegalArgumentException("Неверное положение виджета");w.x=Math.clamp(x,-1,1);w.y=Math.clamp(y,-1,1);}
        public Result apply(){var o=appearance.onboarding();var saved=appearance.withOnboarding(new AppearanceState.Onboarding(VERSION,true,false,false,o.legacyUser()));return result(config,saved,analytics,recording,true,false,false);}
        public Result skip(){if(repeat)return result(initialConfig,initialAppearance,initialAnalytics,initialRecording,false,true,false,initialReview);var o=initialAppearance.onboarding();return result(initialConfig,initialAppearance.withOnboarding(new AppearanceState.Onboarding(VERSION,false,true,false,o.legacyUser())),false,false,false,true,false,initialReview);}
        public Result later(){if(repeat)return result(initialConfig,initialAppearance,initialAnalytics,initialRecording,false,false,true,initialReview);var o=initialAppearance.onboarding();return result(initialConfig,initialAppearance.withOnboarding(new AppearanceState.Onboarding(o.version(),false,false,true,o.legacyUser())),false,false,false,false,true,initialReview);}
        private Result result(ClientConfig config,AppearanceState appearance,boolean analytics,boolean recording,boolean completed,boolean skipped,boolean later){return result(config,appearance,analytics,recording,completed,skipped,later,review);}
        private Result result(ClientConfig config,AppearanceState appearance,boolean analytics,boolean recording,boolean completed,boolean skipped,boolean later,ReviewDraft options){return new Result(config,appearance,analytics,recording,completed,skipped,later,repeat,options.autoOpenReview(),options.retentionPolicy());}
    }
}
