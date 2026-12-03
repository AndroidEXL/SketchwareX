package pro.sketchware.activities.filemanager;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetDialogFragment;

import pro.sketchware.R;
import pro.sketchware.databinding.BottomSheetFileManagerOptionsBinding;

/**
 * Bottom sheet shown when tapping the FAB in {@link FileManagerActivity},
 * offering to import or create files and folders.
 */
public class FileManagerOptionsBottomSheet extends BottomSheetDialogFragment {

    private BottomSheetFileManagerOptionsBinding binding;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = BottomSheetFileManagerOptionsBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        View.OnClickListener listener = v -> {
            dismiss();
            FileManagerActivity activity = (FileManagerActivity) requireActivity();
            activity.onAddOptionSelected(v.getId());
        };

        binding.actionImportFile.setOnClickListener(listener);
        binding.actionCreateFile.setOnClickListener(listener);
        binding.actionImportFolder.setOnClickListener(listener);
        binding.actionCreateFolder.setOnClickListener(listener);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
