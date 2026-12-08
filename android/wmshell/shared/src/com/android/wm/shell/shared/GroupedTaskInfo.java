/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.wm.shell.shared;

import static android.app.WindowConfiguration.windowingModeToString;
import static android.content.Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS;
import static android.view.Display.INVALID_DISPLAY;

import android.annotation.IntDef;
import android.app.ActivityManager.RecentTaskInfo;
import android.app.TaskInfo;
import android.os.BadParcelableException;
import android.os.Parcel;
import android.util.Log;
import android.os.Parcelable;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.android.wm.shell.shared.split.SplitBounds;

import kotlin.collections.CollectionsKt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Simple container for recent tasks which should be presented as a single task within the
 * Overview UI.
 */
public class GroupedTaskInfo implements Parcelable {

    private static final String TAG = "GroupedTaskInfo";

    private static boolean sDumpedReplyParcel;

    private static final int MAX_WIRE_TASK_COUNT = 32;

    public static final int TYPE_FULLSCREEN = 1;
    public static final int TYPE_SPLIT = 2;
    public static final int TYPE_DESK = 3;
    public static final int TYPE_MIXED = 4;

    @IntDef(prefix = {"TYPE_"}, value = {
            TYPE_FULLSCREEN,
            TYPE_SPLIT,
            TYPE_DESK,
            TYPE_MIXED
    })
    public @interface GroupType {}

    /**
     * The ID of the desk that this `GroupedTaskInfo` represents (when the type is `TYPE_DESK`). The
     * value is -1 if this is not a desk.
     */
    private final int mDeskId;

    /**
     * The ID of the display that desk with [mDeskId] is in.
     */
    private final int mDeskDisplayId;

    /**
     * The type of this particular task info, can be one of TYPE_FULLSCREEN, TYPE_SPLIT or
     * TYPE_DESK.
     */
    @GroupType
    protected final int mType;

    /**
     * The list of tasks associated with this single recent task info.
     * TYPE_FULLSCREEN: Contains the stack of tasks associated with a single "task" in overview
     * TYPE_SPLIT: Contains the two split roots of each side
     * TYPE_DESK: Contains the set of tasks currently in freeform mode contained in desk.
     */
    @Nullable
    protected final List<TaskInfo> mTasks;

    /**
     * Only set for TYPE_SPLIT.
     *
     * Information about the split bounds.
     */
    @Nullable
    protected final SplitBounds mSplitBounds;

    /**
     * Only set for TYPE_DESK.
     *
     * TODO(b/348332802): move isMinimized inside each Task object instead once we have a
     *  replacement for RecentTaskInfo
     */
    @Nullable
    protected final int[] mMinimizedTaskIds;

    /**
     * Only set for TYPE_MIXED.
     *
     * The mixed set of task infos in this group.
     */
    @Nullable
    protected final List<GroupedTaskInfo> mGroupedTasks;

    /**
     * Create new for a stack of fullscreen tasks
     */
    public static GroupedTaskInfo forFullscreenTasks(@NonNull TaskInfo task) {
        return new GroupedTaskInfo(/* deskId = */ -1, /* displayId = */ INVALID_DISPLAY,
                List.of(task), null,
                TYPE_FULLSCREEN, /* minimizedFreeformTaskIds = */ null);
    }

    /**
     * Create new for a pair of tasks in split screen
     */
    public static GroupedTaskInfo forSplitTasks(@NonNull TaskInfo task1,
            @NonNull TaskInfo task2, @Nullable SplitBounds splitBounds) {
        return new GroupedTaskInfo(/* deskId = */ -1, /* displayId = */ INVALID_DISPLAY,
                List.of(task1, task2),
                splitBounds, TYPE_SPLIT, /* minimizedFreeformTaskIds = */ null);
    }

    /**
     * Create new for a group of freeform tasks that belong to a single desk.
     */
    public static GroupedTaskInfo forDeskTasks(
            int deskId,
            int deskDisplayId,
            @NonNull List<TaskInfo> tasks,
            @NonNull Set<Integer> minimizedFreeformTaskIds) {
        return new GroupedTaskInfo(deskId, deskDisplayId, tasks, /* splitBounds = */ null,
                TYPE_DESK,
                minimizedFreeformTaskIds.stream().mapToInt(i -> i).toArray());
    }

    /**
     * Create new for a group of grouped task infos, those grouped task infos may not be mixed
     * themselves (ie. multiple depths of mixed grouped task infos are not allowed).
     */
    public static GroupedTaskInfo forMixed(@NonNull List<GroupedTaskInfo> groupedTasks) {
        if (groupedTasks.isEmpty()) {
            throw new IllegalArgumentException("Expected non-empty grouped task list");
        }
        if (groupedTasks.stream().anyMatch(task -> task.mType == TYPE_MIXED)) {
            throw new IllegalArgumentException("Unexpected grouped task list");
        }
        return new GroupedTaskInfo(groupedTasks);
    }

    private GroupedTaskInfo(
            int deskId,
            int deskDisplayId,
            @NonNull List<TaskInfo> tasks,
            @Nullable SplitBounds splitBounds,
            @GroupType int type,
            @Nullable int[] minimizedFreeformTaskIds) {
        mDeskId = deskId;
        mDeskDisplayId = deskDisplayId;
        mTasks = tasks;
        mGroupedTasks = null;
        mSplitBounds = splitBounds;
        mType = type;
        mMinimizedTaskIds = minimizedFreeformTaskIds;
        ensureAllMinimizedIdsPresent(tasks, minimizedFreeformTaskIds);
    }

    private GroupedTaskInfo(@NonNull List<GroupedTaskInfo> groupedTasks) {
        mDeskId = -1;
        mDeskDisplayId = INVALID_DISPLAY;
        mTasks = null;
        mGroupedTasks = groupedTasks;
        mSplitBounds = null;
        mType = TYPE_MIXED;
        mMinimizedTaskIds = null;
    }

    private void ensureAllMinimizedIdsPresent(
            @NonNull List<TaskInfo> tasks,
            @Nullable int[] minimizedFreeformTaskIds) {
        if (minimizedFreeformTaskIds == null) {
            return;
        }
        if (!Arrays.stream(minimizedFreeformTaskIds).allMatch(
                taskId -> tasks.stream().anyMatch(task -> task.taskId == taskId))) {
            throw new IllegalArgumentException("Minimized task IDs contain non-existent Task ID.");
        }
    }

    /**
     * The QuickSwitch SystemUI port writes each recents entry as
     * {@code [taskCount][TaskInfo.writeTaskToParcel bytes ...][groupedTypedList][SplitBounds]
     * [type][minimizedTaskIds]}: an A16-style group without the desk fields, with each task
     * written base-only instead of through RecentTaskInfo.writeToParcel. The tail disambiguates
     * between the pre-desk shape (no groupedTypedList field) and the A16 shape (groupedTypedList
     * written first, null on the recents wire) at runtime so either ROM snapshot parses.
     * Tasks are decoded by replaying their bytes through a scratch parcel with an
     * {@code [id][persistentId]} prefix prepended, so the device's own RecentTaskInfo reader
     * parses its writer's bytes with exact version fidelity regardless of ROM modifications.
     */
    protected GroupedTaskInfo(@NonNull Parcel parcel) {
        final int first = parcel.readInt();
        final int taskCount;
        if (first == -1) {
            mDeskId = parcel.readInt();
            mDeskDisplayId = parcel.readInt();
            taskCount = parcel.readInt();
        } else {
            mDeskId = -1;
            mDeskDisplayId = -1;
            taskCount = first;
        }
        if (taskCount < 0 || taskCount > MAX_WIRE_TASK_COUNT) {
            Log.e(TAG, "Implausible recents entry task count: " + taskCount);
            logParcelWindow(parcel);
            throw new BadParcelableException(
                    "Implausible GroupedTaskInfo task count: " + taskCount);
        }
        final List<TaskInfo> parsedTasks = new ArrayList<>();
        for (int i = 0; i < taskCount; i++) {
            final RecentTaskInfo task;
            try {
                task = readQuickSwitchTask(parcel);
            } catch (RuntimeException e) {
                Log.e(TAG, "Failed to parse recents entry task " + i, e);
                logParcelWindow(parcel);
                throw e;
            }
            if (task == null || task.taskId <= 0 || task.userId < 0 || task.baseIntent == null) {
                Log.e(TAG, "Failed to parse recents entry task " + i
                        + " (null=" + (task == null)
                        + " taskId=" + (task == null ? -1 : task.taskId)
                        + ") endPos=" + parcel.dataPosition());
                logParcelWindow(parcel);
                throw new BadParcelableException("Unparseable QuickSwitch recents entry task");
            }
            parsedTasks.add(task);
        }
        mTasks = parsedTasks;
        mGroupedTasks = null;
        final int marker = parcel.readInt();
        switch (marker) {
            case -1:
                mSplitBounds = parcel.readTypedObject(SplitBounds.CREATOR);
                break;
            case 0:
            case 1:
                mSplitBounds = marker == 1 ? new SplitBounds(parcel) : null;
                break;
            default:
                Log.e(TAG, "Unrecognized recents entry tail marker: " + marker
                        + " endPos=" + parcel.dataPosition());
                if (!sDumpedReplyParcel) {
                    sDumpedReplyParcel = true;
                    logParcelWindow(parcel);
                }
                mSplitBounds = null;
                break;
        }
        mType = parcel.readInt();
        mMinimizedTaskIds = parcel.createIntArray();
        Log.d(TAG, "Parsed QuickSwitch recents entry: tasks=" + mTasks.size() + " type=" + mType
                + " endPos=" + parcel.dataPosition());
        if (mTasks.isEmpty() || mType < TYPE_FULLSCREEN || mType > TYPE_MIXED) {
            Log.e(TAG, "Suspicious recents entry parse: tasks=" + mTasks.size() + " type=" + mType
                    + " endPos=" + parcel.dataPosition());
            if (!sDumpedReplyParcel) {
                sDumpedReplyParcel = true;
                logParcelWindow(parcel);
            }
        }
    }

    /**
     * Reads one task written in the base-only {@link TaskInfo#writeTaskToParcel} format used by
     * the QuickSwitch SystemUI port. The ROM's matching reader is RecentTaskInfo.readFromParcel,
     * which expects an {@code [id][persistentId]} prefix, so the unread bytes are replayed
     * through a scratch parcel with that prefix prepended and parsed by the device framework
     * itself. Binder objects (task token, launch cookies) survive because appendFrom copies the
     * object table. Returns null when the bytes do not decode into a plausible task.
     */
    private static RecentTaskInfo readQuickSwitchTask(Parcel parcel) {
        final int start = parcel.dataPosition();
        final int remaining = parcel.dataSize() - start;
        if (remaining <= 0) {
            return null;
        }
        final Parcel scratch = Parcel.obtain();
        try {
            scratch.writeInt(0);
            scratch.writeInt(0);
            scratch.appendFrom(parcel, start, remaining);
            scratch.setDataPosition(0);
            final RecentTaskInfo info = RecentTaskInfo.CREATOR.createFromParcel(scratch);
            final int consumed = scratch.dataPosition() - 8;
            if (consumed <= 0 || consumed >= remaining) {
                return null;
            }
            parcel.setDataPosition(start + consumed);
            info.id = info.taskId;
            info.persistentId = info.taskId;
            return info;
        } finally {
            scratch.recycle();
        }
    }

    /**
     * Dumps the full reply parcel as 4-byte words with an ASCII rendering. Uses int reads
     * instead of marshall() because reply parcels may contain binder objects, which marshall()
     * refuses. Binders show up as raw flat_binder_object bytes in the dump.
     */
    private static void logParcelWindow(Parcel parcel) {
        final int savedPosition = parcel.dataPosition();
        try {
            parcel.setDataPosition(0);
            final int maxBytes = 8192;
            final int totalInts = Math.min(parcel.dataSize(), maxBytes) / 4;
            Log.e(TAG, "Dumping reply parcel: " + parcel.dataSize() + " bytes"
                    + (parcel.dataSize() > maxBytes ? " (truncated at " + maxBytes + ")" : ""));
            StringBuilder sb = new StringBuilder();
            int lineStart = 0;
            for (int i = 0; i < totalInts; i++) {
                int v = parcel.readInt();
                StringBuilder ascii = new StringBuilder();
                for (int b = 0; b < 4; b++) {
                    int c = (v >>> (b * 8)) & 0xff;
                    ascii.append(c >= 0x20 && c < 0x7f ? (char) c : '.');
                }
                sb.append(String.format("%08x(%s) ", v, ascii));
                if ((i + 1) % 8 == 0 || i == totalInts - 1) {
                    Log.e(TAG, String.format("0x%04x: %s", lineStart * 4, sb));
                    sb.setLength(0);
                    lineStart = i + 1;
                }
            }
        } catch (RuntimeException e) {
            Log.e(TAG, "Failed to dump parcel words", e);
        } finally {
            parcel.setDataPosition(savedPosition);
        }
    }

    /**
     * If TYPE_MIXED, returns the root of the grouped tasks
     * For all other types, returns this task itself
     */
    @NonNull
    public GroupedTaskInfo getBaseGroupedTask() {
        if (mType == TYPE_MIXED) {
            return mGroupedTasks.getFirst();
        }
        return this;
    }

    /**
     * Get primary {@link TaskInfo}.
     * Nullable only if the group if TYPE_DESK, non-null for TYPE_FULLSCREEN and TYPE_SPLIT.
     *
     * @throws IllegalStateException if the group is TYPE_MIXED.
     */
    @Nullable
    public TaskInfo getTaskInfo1() {
        if (mType == TYPE_MIXED) {
            throw new IllegalStateException("No indexed tasks for a mixed task");
        }
        return CollectionsKt.firstOrNull(mTasks);
    }

    /**
     * Get secondary {@link TaskInfo}, used primarily for TYPE_SPLIT, not null for TYPE_SPLIT.
     *
     * @throws IllegalStateException if the group is TYPE_MIXED.
     */
    @Nullable
    public TaskInfo getTaskInfo2() {
        if (mType == TYPE_MIXED) {
            throw new IllegalStateException("No indexed tasks for a mixed task");
        }
        if (mTasks.size() > 1) {
            return mTasks.get(1);
        }
        return null;
    }

    /**
     * @return The task info for the task in this group with the given {@code taskId}.
     */
    @Nullable
    public TaskInfo getTaskById(int taskId) {
        return CollectionsKt.firstOrNull(getTaskInfoList(), taskInfo -> taskInfo.taskId == taskId);
    }

    /**
     * Get all {@link RecentTaskInfo}s grouped together.
     */
    @NonNull
    public List<TaskInfo> getTaskInfoList() {
        if (mType == TYPE_MIXED) {
            return CollectionsKt.flatMap(mGroupedTasks, groupedTaskInfo -> groupedTaskInfo.mTasks);
        } else {
            return mTasks;
        }
    }

    /**
     * @return Whether this grouped task contains a task with the given {@code taskId}.
     */
    public boolean containsTask(int taskId) {
        return getTaskById(taskId) != null;
    }

    /**
     * Returns whether the group is of the given type, if this is a TYPE_MIXED group, then returns
     * whether the root task info is of the given type.
     */
    public boolean isBaseType(@GroupType int type) {
        return getBaseGroupedTask().mType == type;
    }

    /**
     * Return {@link SplitBounds} if this is a split screen entry or {@code null}. Only valid for
     * TYPE_SPLIT.
     */
    @Nullable
    public SplitBounds getSplitBounds() {
        if (mType == TYPE_MIXED) {
            throw new IllegalStateException("No split bounds for a mixed task");
        }
        return mSplitBounds;
    }

    /**
     * Returns the ID of the desk represented by `this` if the type is `TYPE_DESK`, or -1 otherwise.
     */
    public int getDeskId() {
        if (mType == TYPE_MIXED) {
            throw new IllegalStateException("No desk ID for a mixed task");
        }
        return mDeskId;
    }

    /**
     * Returns the ID of the display that hosts the desk represented by [mDeskId].
     */
    public int getDeskDisplayId() {
        if (mType != TYPE_DESK) {
            throw new IllegalStateException("No display ID for non desktop task");
        }
        return mDeskDisplayId;
    }

    /**
     * Get type of this recents entry. One of {@link GroupType}.
     * Note: This is deprecated, callers should use `isBaseType()` and not make assumptions about
     *       specific group types
     */
    @Deprecated
    @GroupType
    public int getType() {
        return mType;
    }

    /**
     * Returns the set of minimized task ids, only valid for TYPE_DESK.
     */
    @Nullable
    public int[] getMinimizedTaskIds() {
        if (mType == TYPE_MIXED) {
            throw new IllegalStateException("No minimized task ids for a mixed task");
        }
        return mMinimizedTaskIds;
    }

    @Override
    public boolean equals(Object obj) {
        if (!(obj instanceof GroupedTaskInfo)) {
            return false;
        }
        GroupedTaskInfo other = (GroupedTaskInfo) obj;
        return mDeskId == other.mDeskId
                && mDeskDisplayId == other.mDeskDisplayId
                && mType == other.mType
                && Objects.equals(mTasks, other.mTasks)
                && Objects.equals(mGroupedTasks, other.mGroupedTasks)
                && Objects.equals(mSplitBounds, other.mSplitBounds)
                && Arrays.equals(mMinimizedTaskIds, other.mMinimizedTaskIds);
    }

    @Override
    public int hashCode() {
        return Objects.hash(mDeskId, mDeskDisplayId, mType, mTasks, mGroupedTasks, mSplitBounds,
                Arrays.hashCode(mMinimizedTaskIds));
    }

    @Override
    public String toString() {
        StringBuilder taskString = new StringBuilder();
        if (mType == TYPE_MIXED) {
            taskString.append("GroupedTasks=" + mGroupedTasks.stream()
                    .map(GroupedTaskInfo::toString)
                    .collect(Collectors.joining(",\n\t", "[\n\t", "\n]")));
        } else {
            taskString.append("Desk ID= ").append(mDeskId).append(", ");
            taskString.append("Desk Display ID=").append(mDeskDisplayId).append(", ");
            taskString.append("Tasks=" + mTasks.stream()
                    .map(taskInfo -> getTaskInfoDumpString(taskInfo))
                    .collect(Collectors.joining(", ", "[", "]")));
            if (mSplitBounds != null) {
                taskString.append(", SplitBounds=").append(mSplitBounds);
            }
            taskString.append(", Type=" + typeToString(mType));
            taskString.append(", Minimized Task IDs=" + Arrays.toString(mMinimizedTaskIds));
        }
        return taskString.toString();
    }

    private String getTaskInfoDumpString(TaskInfo taskInfo) {
        if (taskInfo == null) {
            return null;
        }
        final boolean isExcluded = (taskInfo.baseIntent.getFlags()
                & FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS) != 0;
        return "id=" + taskInfo.taskId
                + " winMode=" + windowingModeToString(taskInfo.getWindowingMode())
                + " visReq=" + taskInfo.isVisibleRequested
                + " vis=" + taskInfo.isVisible
                + " excluded=" + isExcluded
                + " baseIntent="
                + (taskInfo.baseIntent != null && taskInfo.baseIntent.getComponent() != null
                        ? taskInfo.baseIntent.getComponent().flattenToShortString()
                        : "null");
    }

    @Override
    public void writeToParcel(Parcel parcel, int flags) {
        parcel.writeInt(mDeskId);
        parcel.writeInt(mDeskDisplayId);
        // We don't use the parcel list methods because we want to only write the TaskInfo state
        // and not the subclasses (Recents/RunningTaskInfo) whose fields are all deprecated
        final int tasksSize = mTasks != null ? mTasks.size() : 0;
        parcel.writeInt(tasksSize);
        for (int i = 0; i < tasksSize; i++) {
            mTasks.get(i).writeTaskToParcel(parcel, flags);
        }
        parcel.writeTypedList(mGroupedTasks);
        parcel.writeTypedObject(mSplitBounds, flags);
        parcel.writeInt(mType);
        parcel.writeIntArray(mMinimizedTaskIds);
    }

    @Override
    public int describeContents() {
        return 0;
    }

    private String typeToString(@GroupType int type) {
        return switch (type) {
            case TYPE_FULLSCREEN -> "FULLSCREEN";
            case TYPE_SPLIT -> "SPLIT";
            case TYPE_DESK -> "DESK";
            case TYPE_MIXED -> "MIXED";
            default -> "UNKNOWN";
        };
    }

    public static final Creator<GroupedTaskInfo> CREATOR = new Creator() {
        @Override
        public GroupedTaskInfo createFromParcel(Parcel in) {
            return new GroupedTaskInfo(in);
        }

        @Override
        public GroupedTaskInfo[] newArray(int size) {
            return new GroupedTaskInfo[size];
        }
    };
}
