package com.CodeBySonu.VoxSherpa;

import android.animation.*;
import android.app.*;
import android.app.Activity;
import android.content.*;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.media.*;
import android.net.*;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.text.style.*;
import android.util.*;
import android.view.*;
import android.view.View;
import android.view.View.*;
import android.view.animation.*;
import android.webkit.*;
import android.widget.*;
import androidx.annotation.*;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import com.CodeBySonu.VoxSherpa.databinding.*;
import com.google.firebase.FirebaseApp;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.k2fsa.sherpa.onnx.*;
import com.tom_roush.pdfbox.*;
import java.io.*;
import java.text.*;
import java.util.*;
import java.util.regex.*;
import org.json.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.io.File;

import android.graphics.Color;
import android.content.pm.PackageInfo;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import android.content.pm.PackageManager;
import android.content.pm.PackageInfo;
import com.CodeBySonu.VoxSherpa.local.http.HttpServerConfig;
import com.CodeBySonu.VoxSherpa.local.http.LocalHttpBottomSheetFragment;
import com.CodeBySonu.VoxSherpa.local.http.NetworkUtils;
import com.CodeBySonu.VoxSherpa.local.http.VoxHttpServerService;


public class SettingFragmentActivity extends Fragment {
	
	private SettingFragmentBinding binding;
	
	private SharedPreferences sp3;
	private SharedPreferences sp2;
	private SharedPreferences sp1;
	private Intent intent1 = new Intent();
	
	private final VoxHttpServerService.ServerObserver httpObserver = new VoxHttpServerService.ServerObserver() {
		@Override
		public void onStateChanged(boolean isRunning, String errorMessage) {
			updateLocalHttpSubtitle();
		}
		
		@Override
		public void onLogsChanged(java.util.List<String> logs) {
		}
	};
	
	private void updateLocalHttpSubtitle() {
		if (binding == null || getContext() == null) return;
		int port = HttpServerConfig.getPort(getContext());
		if (VoxHttpServerService.isRunning()) {
			String url = NetworkUtils.buildLoopbackUrl(port);
			if (HttpServerConfig.isAllowLan(getContext())) {
				String lan = NetworkUtils.buildLanUrl(port);
				if (lan != null) url = lan;
			}
			binding.tvLocalHttpSubtitle.setText("Active • " + url);
			binding.tvLocalHttpSubtitle.setTextColor(Color.parseColor("#34D399"));
		} else {
			binding.tvLocalHttpSubtitle.setText("Stopped • Port " + port);
			binding.tvLocalHttpSubtitle.setTextColor(Color.parseColor("#718096"));
		}
	}
	
	@Override
	public void onStart() {
		super.onStart();
		VoxHttpServerService.addObserver(httpObserver);
		updateLocalHttpSubtitle();
	}
	
	@Override
	public void onStop() {
		VoxHttpServerService.removeObserver(httpObserver);
		super.onStop();
	}
	
	@NonNull
	@Override
	public View onCreateView(@NonNull LayoutInflater _inflater, @Nullable ViewGroup _container, @Nullable Bundle _savedInstanceState) {
		binding = SettingFragmentBinding.inflate(_inflater, _container, false);
		initialize(_savedInstanceState, binding.getRoot());
		FirebaseApp.initializeApp(getContext());
		initializeLogic();
		return binding.getRoot();
	}
	
	private void initialize(Bundle _savedInstanceState, View _view) {
		sp3 = getContext().getSharedPreferences("sp3", Activity.MODE_PRIVATE);
		sp2 = getContext().getSharedPreferences("sp2", Activity.MODE_PRIVATE);
		sp1 = getContext().getSharedPreferences("sp1", Activity.MODE_PRIVATE);
		
		binding.relativelayout24.setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View _view) {
				try {
					Intent intent = new Intent(Intent.ACTION_VIEW,
					android.net.Uri.parse("market://details?id=com.CodeBySonu.VoxSherpa"));
					intent.setPackage("com.android.vending");
					startActivity(intent);
				} catch (android.content.ActivityNotFoundException e) {
					startActivity(new Intent(
					Intent.ACTION_VIEW,
					android.net.Uri.parse("https://play.google.com/store/apps/details?id=com.CodeBySonu.VoxSherpa")
					));
				} catch (Exception e) {
					e.printStackTrace();
				}
			}
		});
		
		binding.linear2.setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View _view) {
				
				Intent i = new Intent(Intent.ACTION_VIEW);
				i.setData(Uri.parse("https://codebysonu95.github.io/VoxSherpa-TTS/assets/Privacy.html"));
				startActivity(i);
			}
		});
		
		binding.linear3.setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View _view) {
				Intent intent = new Intent(Intent.ACTION_VIEW,
				android.net.Uri.parse("https://github.com/CodeBySonu95/VoxSherpa-TTS"));
				intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
				
				try {
					startActivity(intent);
				} catch (android.content.ActivityNotFoundException e) {
					android.widget.Toast.makeText(getContext(), "No browser found", android.widget.Toast.LENGTH_SHORT).show();
				}
			}
		});
		
		binding.linear7.setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View _view) {
				PackageManager pm = getActivity().getPackageManager();
				String versionName = "unknown";
				
				try {
					PackageInfo pInfo = pm.getPackageInfo(getActivity().getPackageName(), 0);
					versionName = pInfo.versionName;
				} catch (Exception e) {}
				
				String body =
				"App Version: " + versionName + "\n" +
				"Device: " + Build.MODEL + "\n" +
				"Android: " + Build.VERSION.RELEASE + "\n\n" +
				"Your feedback:\n";
				
				// 🚀 NAYA LOGIC: ACTION_SENDTO aur mailto: scheme ka use karein
				Intent intent = new Intent(Intent.ACTION_SENDTO);
				intent.setData(Uri.parse("mailto:")); // Ye STRICTLY sirf email apps ko bulayega (PayPal, WhatsApp blocked)
				intent.putExtra(Intent.EXTRA_EMAIL, new String[]{"codebysonu95@gmail.com"});
				intent.putExtra(Intent.EXTRA_SUBJECT, "VoxSherpa Feedback");
				intent.putExtra(Intent.EXTRA_TEXT, body);
				
				try {
					startActivity(Intent.createChooser(intent, "Send Feedback via..."));
				} catch (ActivityNotFoundException e) {
					if (getView() != null) {
						Snackbar.make(getView(), "No email app found on your device.", Snackbar.LENGTH_SHORT)
						.setBackgroundTint(Color.parseColor("#FF4B4B")).setTextColor(Color.WHITE).show();
					} else {
						Toast.makeText(getContext(), "No email app found on your device.", Toast.LENGTH_SHORT).show();
					}
				}
				
			}
		});
		
		binding.linear12.setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View _view) {
				intent1.setClass(getContext().getApplicationContext(), TtssettingsActivity.class);
				startActivity(intent1);
			}
		});
		
		binding.localHttpLinear.setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View _view) {
				LocalHttpBottomSheetFragment.show(getChildFragmentManager());
			}
		});
	}
	
	private void initializeLogic() {
		// 1. App Version Setup (Dynamic fetch)
		try {
			PackageInfo pInfo = getContext().getPackageManager().getPackageInfo(getContext().getPackageName(), 0);
			String version = pInfo.versionName;
			binding.textview73.setText("v" + version + "-stable");
		} catch (Exception e) {
			binding.textview73.setText("v1.0.0-stable"); // Fallback
		}
		
		// 2. Switches Setup (Default: OFF)
		boolean isPunctuationOn = sp3.getBoolean("smart_punct", false);
		boolean isEmotionOn = sp3.getBoolean("emotion_tags", false);
		boolean isMultiSpeakerOn = sp3.getBoolean("multi_speaker_tags", false);
		boolean isMmsOn = sp3.getBoolean("mms_models_enabled", false); // Added MMS state
		
		binding.switchPunctuation.setChecked(isPunctuationOn);
		binding.switchEmotion.setChecked(isEmotionOn);
		binding.switchMultiSpeakers.setChecked(isMultiSpeakerOn);
		binding.switchMms.setChecked(isMmsOn); // Added MMS switch binding
		
		// Punctuation Switch Setup
		binding.switchPunctuation.setOnCheckedChangeListener((buttonView, isChecked) -> {
			sp3.edit().putBoolean("smart_punct", isChecked).apply();
		});
		
		// Emotion Switch Setup
		binding.switchEmotion.setOnCheckedChangeListener((buttonView, isChecked) -> {
			if (isChecked) {
				new MaterialAlertDialogBuilder(getContext())
				.setTitle("Beta Feature")
				.setMessage("Emotion tagging is currently in beta. Please note that it may not perform perfectly with all voice models. Do you wish to continue?")
				.setPositiveButton("Continue", (dialog, which) -> {
					sp3.edit().putBoolean("emotion_tags", true).apply();
					dialog.dismiss();
				})
				.setNegativeButton("Cancel", (dialog, which) -> {
					buttonView.setChecked(false); 
					dialog.dismiss();
				})
				.setCancelable(false)
				.show();
			} else {
				sp3.edit().putBoolean("emotion_tags", false).apply();
			}
		});
		
		// Multi-Speaker Switch Setup
		binding.switchMultiSpeakers.setOnCheckedChangeListener((buttonView, isChecked) -> {
			if (isChecked) {
				new MaterialAlertDialogBuilder(getContext())
				.setTitle("Multi-Speaker Notice")
				.setMessage("This feature is currently available only for multi-speaker Piper models. It does not support single voice Piper or Kokoro models.")
				.setPositiveButton("OK", (dialog, which) -> {
					sp3.edit().putBoolean("multi_speaker_tags", true).apply();
					dialog.dismiss();
				})
				.setNegativeButton("Cancel", (dialog, which) -> {
					buttonView.setChecked(false);
					dialog.dismiss();
				})
				.setCancelable(false)
				.show();
			} else {
				sp3.edit().putBoolean("multi_speaker_tags", false).apply();
			}
		});
		
		// MMS Switch Setup (Added Logic)
		binding.switchMms.setOnCheckedChangeListener((buttonView, isChecked) -> {
			if (isChecked) {
				new MaterialAlertDialogBuilder(getContext())
				.setTitle("MMS Community Models")
				.setMessage("This will add 1100+ low-resource language models to the Models tab. These are Facebook MMS models — quality varies by language. Downloaded models will be kept if you turn this off later.")
				.setPositiveButton("Enable", (dialog, which) -> {
					sp3.edit().putBoolean("mms_models_enabled", true).apply();
					dialog.dismiss();
				})
				.setNegativeButton("Cancel", (dialog, which) -> {
					buttonView.setChecked(false);
					dialog.dismiss();
				})
				.setCancelable(false)
				.show();
			} else {
				sp3.edit().putBoolean("mms_models_enabled", false).apply();
			}
		});
		
		// 3. Pitch SeekBar Setup
		float currentPitch = sp3.getFloat("voice_pitch", 1.0f);
		int pitchProgress;
		if (currentPitch <= 1.0f) {
			pitchProgress = (int) (((currentPitch - 0.25f) / 0.75f) * 50f);
		} else {
			pitchProgress = 50 + (int) (((currentPitch - 1.0f) / 1.0f) * 50f);
		}
		
		binding.seekbarPitch.setMax(100);
		binding.seekbarPitch.setProgress(pitchProgress);
		binding.pitchTv.setText(String.format(Locale.US, "%.2f", currentPitch));
		
		binding.seekbarPitch.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
			@Override
			public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
				float pitchValue;
				if (progress <= 50) {
					pitchValue = 0.25f + (progress / 50f) * 0.75f; 
				} else {
					pitchValue = 1.0f + ((progress - 50) / 50f) * 1.0f;
				}
				binding.pitchTv.setText(String.format(Locale.US, "%.2f", pitchValue));
			}
			@Override 
			public void onStartTrackingTouch(SeekBar seekBar) {}
			@Override 
			public void onStopTrackingTouch(SeekBar seekBar) {
				float pitchValue;
				int progress = seekBar.getProgress();
				if (progress <= 50) {
					pitchValue = 0.25f + (progress / 50f) * 0.75f; 
				} else {
					pitchValue = 1.0f + ((progress - 50) / 50f) * 1.0f;
				}
				sp3.edit().putFloat("voice_pitch", pitchValue).apply();
			}
		});
		
		// 4. Speed SeekBar Setup
		float currentSpeed = sp3.getFloat("voice_speed", 1.0f);
		int speedProgress;
		if (currentSpeed <= 1.0f) {
			speedProgress = (int) (((currentSpeed - 0.25f) / 0.75f) * 50f);
		} else {
			speedProgress = 50 + (int) (((currentSpeed - 1.0f) / 1.0f) * 50f);
		}
		
		binding.seekbarSpeed.setMax(100);
		binding.seekbarSpeed.setProgress(speedProgress);
		binding.speedTv.setText(String.format(Locale.US, "%.2fx", currentSpeed));
		
		binding.seekbarSpeed.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
			@Override
			public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
				float speedValue;
				if (progress <= 50) {
					speedValue = 0.25f + (progress / 50f) * 0.75f;
				} else {
					speedValue = 1.0f + ((progress - 50) / 50f) * 1.0f;
				}
				binding.speedTv.setText(String.format(Locale.US, "%.2fx", speedValue));
			}
			@Override 
			public void onStartTrackingTouch(SeekBar seekBar) {}
			@Override 
			public void onStopTrackingTouch(SeekBar seekBar) {
				float speedValue;
				int progress = seekBar.getProgress();
				if (progress <= 50) {
					speedValue = 0.25f + (progress / 50f) * 0.75f;
				} else {
					speedValue = 1.0f + ((progress - 50) / 50f) * 1.0f;
				}
				sp3.edit().putFloat("voice_speed", speedValue).apply();
			}
		});
		
		// 5. Silence (Pause) SeekBar Setup
		float currentSilence = sp3.getFloat("silence_scale", 0.2f);
		binding.seekbarSilencePause.setMax(100);
		binding.seekbarSilencePause.setProgress((int) (currentSilence * 100));
		binding.silenceTv.setText(String.format(Locale.US, "%.2f", currentSilence));
		
		binding.seekbarSilencePause.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
			@Override
			public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
				float silenceValue = progress / 100.0f;
				binding.silenceTv.setText(String.format(Locale.US, "%.2f", silenceValue));
			}
			
			@Override 
			public void onStartTrackingTouch(SeekBar seekBar) {
				boolean hideWarning = sp3.getBoolean("hide_silence_warning", false);
				
				if (!hideWarning) {
					CheckBox dontShowAgainCb = new CheckBox(getContext());
					dontShowAgainCb.setText("Do not ask me again");
					
					LinearLayout layout = new LinearLayout(getContext());
					layout.setOrientation(LinearLayout.VERTICAL);
					layout.setPadding(60, 20, 60, 0); 
					layout.addView(dontShowAgainCb);
					
					new MaterialAlertDialogBuilder(getContext())
					.setTitle("Silence & Pause Info")
					.setMessage("This slider adjusts the pause duration between sentences.\n\nNote: 'Emotion Tags' must be enabled for this feature to work.")
					.setView(layout)
					.setPositiveButton("Got it", (dialog, which) -> {
						if (dontShowAgainCb.isChecked()) {
							sp3.edit().putBoolean("hide_silence_warning", true).apply();
						}
						dialog.dismiss();
					})
					.setNegativeButton("Cancel", (dialog, which) -> {
						float savedVal = sp3.getFloat("silence_scale", 0.2f);
						seekBar.setProgress((int) (savedVal * 100));
						dialog.dismiss();
					})
					.setCancelable(false)
					.show();
				}
			}
			
			@Override 
			public void onStopTrackingTouch(SeekBar seekBar) {
				float finalSilence = seekBar.getProgress() / 100.0f;
				sp3.edit().putFloat("silence_scale", finalSilence).apply();
			}
		});
		
		// 6. Storage & Models Calculation
		String savedData = sp1.getString("models_data", "[]");
		int downloadedModelCount = 0;
		long totalActualSizeBytes = 0;
		
		try {
			ArrayList<HashMap<String, Object>> modelList = new Gson().fromJson(savedData, new TypeToken<ArrayList<HashMap<String, Object>>>(){}.getType());
			if (modelList != null) {
				for (HashMap<String, Object> model : modelList) {
					String onnxPath = model.containsKey("onnx_path") && model.get("onnx_path") != null ? model.get("onnx_path").toString() : "";
					String tokensPath = model.containsKey("tokens_path") && model.get("tokens_path") != null ? model.get("tokens_path").toString() : "";
					
					if (!onnxPath.isEmpty()) {
						downloadedModelCount++;
						
						File onnxFile = new File(onnxPath);
						if (onnxFile.exists()) {
							totalActualSizeBytes += onnxFile.length();
						}
						
						if (!tokensPath.isEmpty()) {
							File tokensFile = new File(tokensPath);
							if (tokensFile.exists()) {
								totalActualSizeBytes += tokensFile.length();
							}
						}
					}
				}
			}
		} catch (Exception e) { }
		
		binding.textview68.setText(downloadedModelCount + " local models imported");
		
		double sizeInMB = totalActualSizeBytes / (1024.0 * 1024.0);
		if (sizeInMB > 1024) {
			binding.totalSizeCountTv.setText(String.format(Locale.US, "%.2f GB", sizeInMB / 1024.0));
		} else {
			binding.totalSizeCountTv.setText(String.format(Locale.US, "%.2f MB", sizeInMB));
		}
		
		// 7. Clear Cache Logic
		binding.clearCiv.setOnClickListener(view -> {
			new MaterialAlertDialogBuilder(getContext())
			.setTitle("Clear All Cache")
			.setMessage("This will delete all imported ONNX models and reset settings. Are you sure?")
			.setPositiveButton("Clear", (dialog, which) -> {
				String currentData = sp1.getString("models_data", "[]");
				try {
					ArrayList<HashMap<String, Object>> mList = new Gson().fromJson(currentData, new TypeToken<ArrayList<HashMap<String, Object>>>(){}.getType());
					if (mList != null) {
						for (HashMap<String, Object> model : mList) {
							String oPath = model.containsKey("onnx_path") && model.get("onnx_path") != null ? model.get("onnx_path").toString() : "";
							String tPath = model.containsKey("tokens_path") && model.get("tokens_path") != null ? model.get("tokens_path").toString() : "";
							
							if (!oPath.isEmpty()) new File(oPath).delete();
							if (!tPath.isEmpty()) new File(tPath).delete();
						}
					}
				} catch (Exception e) {}
				
				File modelsDir = new File(getContext().getFilesDir(), "PiperModels");
				if (modelsDir.exists() && modelsDir.isDirectory()) {
					File[] files = modelsDir.listFiles();
					if (files != null) {
						for (File f : files) f.delete();
					}
				}
				
				sp1.edit().clear().apply();
				sp3.edit().clear().apply(); 
				
				binding.textview68.setText("0 local models imported");
				binding.totalSizeCountTv.setText("0.00 MB");
				
				binding.switchPunctuation.setChecked(false);
				binding.switchEmotion.setChecked(false);
				binding.switchMultiSpeakers.setChecked(false);
				binding.switchMms.setChecked(false); // Reset MMS toggle as well
				
				binding.seekbarPitch.setProgress(50);
				binding.seekbarSpeed.setProgress(50);
				binding.seekbarSilencePause.setProgress(20); 
				
				Snackbar.make(view, "Cache and models cleared successfully", Snackbar.LENGTH_SHORT)
				.setBackgroundTint(Color.parseColor("#1D61FF")).setTextColor(Color.WHITE).show();
			})
			.setNegativeButton("Cancel", null)
			.show();
		});
		
	}
	
}
