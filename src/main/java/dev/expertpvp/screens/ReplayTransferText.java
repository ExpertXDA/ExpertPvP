package dev.expertpvp.screens;

import dev.expertpvp.i18n.UiText;
import dev.expertpvp.replay.storage.EprjException;
import dev.expertpvp.replay.storage.fs.ManagedFsException;
import dev.expertpvp.replay.storage.library.ReplayStorageService;
import dev.expertpvp.replay.storage.library.StorageModel;
import dev.expertpvp.replay.storage.transport.ReplayTransferService.Status;
import dev.expertpvp.review.StorageUiText;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Pure product wording; raw IO/protocol diagnostics are never rendered as player instructions. */
final class ReplayTransferText {
    private ReplayTransferText(){}
    static String result(Status status){return switch(status){
        case IMPORTED_SAVED->UiText.tr("expertpvp.ui.imported_recording_saved_separately_original_unchang_db29c610");
        case EXPORTED->UiText.tr("expertpvp.ui.new_copy_created_and_verified_original_recording_unc_daa23b48");
        case STALE_SOURCE->UiText.tr("expertpvp.ui.data_changed_after_verification_verify_it_or_reopen__c84244ec");
        case STALE_REVISION->UiText.tr("expertpvp.ui.recording_contents_changed_reopen_export_52f1af30");
        case CANCELLED->UiText.tr("expertpvp.ui.operation_canceled_original_files_preserved_b511a020");
        case UNSUPPORTED->UiText.tr("expertpvp.ui.this_recording_or_file_system_cannot_be_processed_sa_0b95d868");
        case QUOTA_REACHED->UiText.tr("expertpvp.ui.insufficient_permitted_storage_or_memory_for_this_op_346f2a13");
        case IO_FAILED->UiText.tr("expertpvp.ui.file_operation_not_confirmed_check_disk_access_d1e006ac");
        case CLOSE_UNCERTAIN->UiText.tr("expertpvp.ui.file_closure_unconfirmed_original_recording_remains__84ce81fd");
    };}
    static String privacyUnavailable(){return UiText.tr("expertpvp.ui.some_data_cannot_be_safely_redacted_yet_you_can_expo_fb896a5c");}
    static String error(Throwable failure){
        while((failure instanceof CompletionException||failure instanceof ExecutionException)&&failure.getCause()!=null)failure=failure.getCause();
        if(failure instanceof CancellationException)return result(Status.CANCELLED);
        if(failure instanceof InvalidPathException)return UiText.tr("expertpvp.ui.check_the_local_file_path_c559a5c3");
        if(failure instanceof FileAlreadyExistsException)return UiText.tr("expertpvp.ui.a_file_with_this_name_already_exists_choose_another__67b18de8");
        if(failure instanceof NoSuchFileException)return UiText.tr("expertpvp.ui.file_or_folder_not_found_check_the_path_d974a16f");
        if(failure instanceof AccessDeniedException)return UiText.tr("expertpvp.ui.cannot_access_file_or_folder_check_permissions_06415340");
        if(failure instanceof ReplayStorageService.StorageException storage)return StorageUiText.result(new StorageModel.Result(storage.code(),"",null,0));
        if(failure instanceof ManagedFsException fs)return switch(fs.code()){
            case CLOSE_UNCERTAIN->result(Status.CLOSE_UNCERTAIN);case CANCELLED->result(Status.CANCELLED);
            case BUSY->UiText.tr("expertpvp.ui.file_is_in_use_close_the_player_and_try_again_ef2ed9a2");
            case NOT_FOUND->UiText.tr("expertpvp.ui.file_or_folder_not_found_check_the_path_d974a16f");
            case UNSAFE_PATH,REPARSE_POINT,HARD_LINK->UiText.tr("expertpvp.ui.this_path_cannot_be_used_safely_choose_a_regular_loc_7d280794");
            case SIZE_LIMIT,ADMISSION_LIMIT->UiText.tr("expertpvp.ui.file_exceeds_import_limits_41b5d1bc");
            case UNSUPPORTED->result(Status.UNSUPPORTED);default->result(Status.IO_FAILED);
        };
        if(failure instanceof EprjException rejected){String code=rejected.code();if(code.startsWith("PRIVACY"))return privacyUnavailable();return switch(code){
            case "CANCELLED"->result(Status.CANCELLED);case "SOURCE_CHANGED"->result(Status.STALE_SOURCE);case "STALE_REVISION"->result(Status.STALE_REVISION);case "TRANSPORT_CLOSE_UNCERTAIN"->result(Status.CLOSE_UNCERTAIN);
            case "MEMORY_LIMIT"->UiText.tr("expertpvp.ui.insufficient_memory_close_the_player_and_try_again_eb7c65fa");
            case "FILE_LIMIT","TRANSPORT_LIMIT","COMPANION_LIMIT","BUNDLE_LIMIT"->UiText.tr("expertpvp.ui.file_exceeds_import_limits_41b5d1bc");
            case "NOT_READY","TRANSPORT_NOT_READY"->UiText.tr("expertpvp.ui.recording_incomplete_recover_a_copy_first_83178426");
            default->UiText.tr("expertpvp.ui.file_is_corrupt_or_its_version_is_unsupported_origin_6e33abe7");
        };}
        return result(Status.IO_FAILED);
    }
    static String saveLabel(boolean protectedView,List<ReplayStorageService.RecordingInfo> recordings){
        if(!protectedView)return UiText.tr("expertpvp.ui.save_b4d30cae");
        if(recordings.stream().anyMatch(r->r.operation()==StorageModel.Operation.SAVE_PENDING_MOVE))return UiText.tr("expertpvp.ui.pending_move_8ff1585e");
        if(recordings.isEmpty()||recordings.stream().anyMatch(r->r.journalBytes()<64))return UiText.tr("expertpvp.ui.no_recording_file_e491a8c3");
        if(recordings.stream().allMatch(r->r.placement()==StorageModel.Placement.SAVED&&r.operation()==StorageModel.Operation.NONE&&(r.publication()==StorageModel.Publication.READY||r.publication()==StorageModel.Publication.RECOVERED_PARTIAL)))return UiText.tr("expertpvp.ui.saved_2fe8f2fd");
        return UiText.tr("expertpvp.ui.protected_a9ec27d8");
    }
}
