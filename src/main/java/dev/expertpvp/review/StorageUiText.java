package dev.expertpvp.review;

import dev.expertpvp.i18n.UiText;
import dev.expertpvp.replay.storage.library.StorageModel;

/** Product messages are separate from IO diagnostics and raw protocol status strings. */
public final class StorageUiText {
    public enum Action { UPDATE, SAVE, DELETE, RECOVER }
    private StorageUiText() { }
    /** A pending request is acknowledged, but its text must never claim physical completion. */
    public static boolean accepted(StorageModel.Result result){return result.completed()
        ||result.code()==StorageModel.Code.PROTECTED_PENDING_MOVE||result.code()==StorageModel.Code.DELETE_PENDING;}
    public static boolean saveProtected(StorageModel.Result result){return result!=null
        &&(result.code()==StorageModel.Code.SAVED||result.code()==StorageModel.Code.PROTECTED_PENDING_MOVE);}
    public static String result(StorageModel.Result result){return result(result,Action.UPDATE);}
    public static String result(StorageModel.Result result,Action action){return switch(result.code()){
        case OK->action==Action.DELETE?UiText.tr("expertpvp.ui.recording_detached_from_this_match_shared_files_reta_805fa9ce"):UiText.tr("expertpvp.ui.changes_applied_e5a56433");
        case SAVED->UiText.tr("expertpvp.ui.recording_saved_45875c1f");
        case PROTECTED_PENDING_MOVE->UiText.tr("expertpvp.ui.recording_protected_moving_will_finish_after_the_pla_e83c954d");
        case DELETE_PENDING->UiText.tr("expertpvp.ui.deletion_scheduled_waiting_for_file_release_42aa12cb");
        case DELETED->UiText.tr("expertpvp.ui.recording_deleted_statistics_and_notes_retained_c87b9729");
        case BUSY->UiText.tr("expertpvp.ui.recording_is_in_use_close_the_player_and_try_again_6ac6b7e4");
        case QUOTA_REACHED->UiText.tr("expertpvp.ui.insufficient_permitted_space_for_recording_b9e5865c");
        case IO_FAILED->UiText.tr("expertpvp.ui.file_operation_unconfirmed_check_disk_access_74f14923");
        case UNSAFE_PATH->UiText.tr("expertpvp.ui.unsafe_or_changed_path_files_preserved_bb05a2a6");
        case STALE_REVISION->UiText.tr("expertpvp.ui.data_changed_in_another_window_refresh_the_library_4fb20a49");
        case UNSUPPORTED->UiText.tr("expertpvp.ui.this_file_system_or_recording_version_is_unsupported_c65d7614");
        case NOT_FOUND->UiText.tr("expertpvp.ui.recording_file_unavailable_statistics_can_be_viewed__597e3934");
        case CANCELLED->UiText.tr("expertpvp.ui.operation_canceled_00cbde2e");
        case CLOSE_UNCERTAIN->UiText.tr("expertpvp.ui.file_closure_unconfirmed_recording_remains_protected_ae45d6f7");
    };}
}
