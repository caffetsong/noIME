package com.kingzcheung.xime.rime;

import java.io.File;
import java.util.concurrent.locks.LockSupport;

/** Standalone replay harness for the installed library; no application classes are loaded. */
public final class RimeEngine {
    private long lastReplayKey;

    public static void loadReplayLibrary(String directory) {
        boolean windows = File.separatorChar == '\\';
        File runtime = new File(directory, "onnxruntime.dll");
        if (windows && runtime.isFile()) System.load(runtime.getAbsolutePath());
        System.load(new File(directory, windows ? "librime_jni.dll" : "librime_jni.so").getAbsolutePath());
    }

    /** Wait until the next 50 ms key start. Processing time counts toward the interval. */
    public long beginReplayKey() {
        if (lastReplayKey != 0) waitForKeyInterval(lastReplayKey, 50);
        lastReplayKey = System.nanoTime();
        return lastReplayKey;
    }

    public static void waitForKeyInterval(long startNanos, long intervalMillis) {
        // A timed park on the Windows host can round 50 ms up to four 15.6 ms ticks.
        // Yield near the deadline there. Linux and Android can sleep the whole interval.
        long coarseTick = File.separatorChar == '\\' ? 16_000_000L : 0;
        long remaining;
        while ((remaining = intervalMillis * 1_000_000L - (System.nanoTime() - startNanos)) > 0) {
            if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("Replay interrupted");
            if (remaining > coarseTick) LockSupport.parkNanos(remaining - coarseTick);
            else Thread.yield();
        }
    }

    public native void nativeInitialize(String userDataDir, String sharedDataDir);
    public native boolean nativeStartMaintenance(boolean full);
    public native boolean nativeIsMaintaining();
    public native boolean nativeCreateSession();
    public native String[][] nativeLookupCandidates(String schema, String code, int limit);
    public native int nativeLearnContext(String rows);
    public native boolean nativeSwitchSchema(String schema);
    public native boolean nativeSetAuxCode(byte[] spec);
    public native byte[] nativeGetAuxCode();
    public native void nativeSetAuxAuto(byte[] table);
    public native boolean nativeEnsureT9SchemaPatches(String schema);
    public native String nativeGetCurrentSchema();
    public native String nativeGetSchemaString(String schema, String key);
    public native void nativeSetOption(String option, boolean value);
    public native void nativeSetNeighborMap(String encoded);
    public native void nativeSetTouchCosts(String encoded);
    public native void nativeSetT9LeftContext(String text);
    public native void nativeSetTextAfter(String text);
    public native void nativeSetTextRemoved(String text);
    public native void nativeNoteTypedText(String text);
    public native void nativeNoteOtherField(boolean forget);
    public native boolean nativeProcessKey(int keycode, int mask);
    public native void nativeT9FlushRimeInput();
    public native void nativeT9ClearComposition(int mode);
    public native boolean nativeT9SelectPinyinDirect(String pinyin, int digitLength);
    public native boolean nativeT9SelectCandidate(String pinyin, String text, int textLength);
    public native boolean nativeT9LeavesDigits(String text);
    public native boolean nativeT9FixLetter(String letter);
    public native int nativeT9RefinementState();
    public native boolean nativeRefineT9Sentences();
    public native boolean nativeRefineOmission();
    public native boolean nativeRefineWords();
    public native String nativeT9ScoringStatus();
    public native String nativeGetInput();
    public native boolean nativeSetInput(String input);
    public native String[] nativePinyinEditSnapshot();
    public native void nativeSetCaret(int caret);
    public native String[] nativePinyinSyllableOptions();
    public native String[] nativeSentenceEditSnapshot();
    public native String[] nativeSentenceEditCandidates(String code, int[] selected, int originalBegin, int originalEnd);
    public native boolean nativeApplySentenceEdit(String input, String sentence, int start, int end,
                                                  String code, String replacement, int[] lengths, int[] choices);
    public native boolean nativeSelectPinyinSyllable(String expectedInput, String expectedSchema, int start, int end, int syllableId);
    public native int nativePinyinSyllablesChosen();
    public native boolean nativeUndoPinyinSyllable(String expectedInput, String expectedSchema);
    public native boolean nativeSelectCandidateByGlobalIndex(int index);
    public native String nativeCommit();
    public native int nativeForgetCandidate(int index, boolean global);
    public native boolean nativeSetCandidatePinned(String text, boolean pinned);
    public native void nativeSetIncognito(boolean on);
    public native String nativeOpenccConvert(String configPath, String text);
    public native String nativeT9GetRemainingDigits();
    public native int nativeT9GetAndConsumeUndoneRightCommitCount();
    public native String[][] nativeInspectCandidates(int limit);
    public native void nativeDestroy();
    public native boolean nativeT9Memorize(String text, String pinyin);
    public native int nativeUnlearn(String rows);
    public native boolean nativeExportUserDictForUndo(String file);
    // Host replay only (tools/ime_lab/host_replay/host_replay_jni.cc); absent from the Android library.
    public native String[] nativeHostWorkCounterNames();
    public native long[] nativeHostTakeWorkCounters();
    public native long[] nativeHostRestoreUserDict(String snapshot, String dictName);
    public native void nativeKeyWaiting(boolean commit);
    public native void nativeListWaiting();
    public native boolean nativeRefinementGaveWay();
    public native void nativeRestSecondModel();
    public native void nativeSetRefinementAwaited(boolean awaited);

    public native boolean nativeHideCandidateText(String text);
    public native boolean nativeRestoreHiddenCandidate(String text);
    public native int nativeLearn(String rows);
    public native int nativeRestoreUserDict(String file);

    // Read by the app without the engine lock (OffLockProbe).
    public native String[] nativeGetAvailableSchemas();
    public native String[] nativeGetSchemaList(String schema, String key);
    public native String nativeGetUserConfigString(String key);
    public native boolean nativeGetUserConfigBool(String key);
    public native boolean nativeSetUserConfigString(String key, String value);
    public native boolean nativeSetUserConfigBool(String key, boolean value);
    public native void nativeReleaseT9ModelPages();
}
