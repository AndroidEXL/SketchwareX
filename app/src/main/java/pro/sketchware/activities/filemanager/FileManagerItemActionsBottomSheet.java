package pro.sketchware.activities.filemanager;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetDialogFragment;

import java.io.File;

import pro.sketchware.R;
import pro.sketchware.databinding.BottomSheetFileManagerActionsBinding;

/**
 * Bottom sheet shown when long-pressing an entry in {@link FileManagerActivity},
 * offering rename and delete actions for the selected file or folder.
 */
public class FileManagerItemActionsBottomSheet extends BottomSheetDialogFragment {

    private BottomSheetFileManagerActionsBinding binding;

    public static FileManagerItemActionsBottomSheet newInstance(String filePath) {
        FileManagerItemActionsBottomSheet sheet = new FileManagerItemActionsBottomSheet();
        Bundle args = new Bundle();
        args.putString("file_path", filePath);
        sheet.setArguments(args);
        return sheet;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        binding = BottomSheetFileManagerActionsBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        Bundle args = getArguments();
        if (args == null || args.getString("file_path") == null) {
            dismiss();
            return;
        }

        File target = new File(args.getString("file_path"));
        binding.tvTitle.setText(target.getName());

        binding.actionRename.setOnClickListener(v -> {
            dismiss();
            ((FileManagerActivity) requireActivity()).onItemActionSelected(target, R.id.action_rename);
        });

        binding.actionDelete.setOnClickListener(v -> {
            dismiss();
            ((FileManagerActivity) requireActivity()).onItemActionSelected(target, R.id.action_delete);
        });
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
