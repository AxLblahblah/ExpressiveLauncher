/*
 * Copyright (C) 2018 The Android Open Source Project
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
 * limitations under the License
 */

package com.android.systemui.shared.system;

import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;
import android.view.RemoteAnimationTarget;
import android.view.SurfaceControl;
import android.window.PictureInPictureSurfaceTransaction;
import android.window.WindowAnimationState;

import com.android.internal.os.IResultReceiver;
import com.android.wm.shell.recents.IRecentsAnimationController;

/**
 * Speaks the binder protocol of the device's recents controller directly.
 *
 * <p>The transaction codes below match the on-device shell implementation, which orders its
 * interface methods differently from the AOSP stub compiled into this app (codes 2 and 3 are
 * swapped, the shell inserts screenshotTask first, and setInputConsumerEnabled /
 * setWillFinishToHome / detachNavigationBarFromApp occupy codes 4/5/6 in that order before
 * handOffAnimation).
 */
public class RecentsAnimationControllerCompat {

    private static final String TAG = RecentsAnimationControllerCompat.class.getSimpleName();

    private static final String DESCRIPTOR =
            "com.android.wm.shell.recents.IRecentsAnimationController";

    private static final int TRANSACTION_SET_FINISH_TASK_TRANSACTION = 2;
    private static final int TRANSACTION_FINISH = 3;
    private static final int TRANSACTION_SET_INPUT_CONSUMER_ENABLED = 4;
    private static final int TRANSACTION_SET_WILL_FINISH_TO_HOME = 5;
    private static final int TRANSACTION_DETACH_NAVIGATION_BAR_FROM_APP = 6;
    private static final int TRANSACTION_HAND_OFF_ANIMATION = 7;

    private final IBinder mRemote;

    public RecentsAnimationControllerCompat() {
        mRemote = null;
    }

    public RecentsAnimationControllerCompat(IRecentsAnimationController animationController) {
        mRemote = animationController.asBinder();
    }

    public void setInputConsumerEnabled(boolean enabled) {
        transactBoolean(TRANSACTION_SET_INPUT_CONSUMER_ENABLED, enabled,
                "Failed to set input consumer enabled state");
    }

    /**
     * Sets the final surface transaction on a Task. This is used by Launcher to notify the system
     * that animating Activity to PiP has completed and the associated task surface should be
     * updated accordingly. This should be called before `finish`
     * @param taskId Task id of the Activity in PiP mode.
     * @param finishTransaction leash operations for the final transform.
     * @param overlay the surface control for an overlay being shown above the pip (can be null)
     */
    public void setFinishTaskTransaction(int taskId,
            PictureInPictureSurfaceTransaction finishTransaction,
            SurfaceControl overlay) {
        if (mRemote == null) {
            return;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(taskId);
            data.writeTypedObject(finishTransaction, 0);
            data.writeTypedObject(overlay, 0);
            mRemote.transact(TRANSACTION_SET_FINISH_TASK_TRANSACTION, data, reply, 0);
            reply.readException();
        } catch (RemoteException e) {
            Log.d(TAG, "Failed to set finish task bounds", e);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /**
     * Finish the current recents animation.
     * @param toHome Going to home or back to the previous app.
     * @param sendUserLeaveHint determines whether userLeaveHint will be set true to the previous
     *                          app.
     */
    public void finish(boolean toHome, boolean sendUserLeaveHint, IResultReceiver finishCb) {
        if (mRemote == null) {
            sendFinishCallback(finishCb);
            return;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeBoolean(toHome);
            data.writeBoolean(sendUserLeaveHint);
            data.writeStrongInterface(finishCb);
            mRemote.transact(TRANSACTION_FINISH, data, reply, 0);
            reply.readException();
        } catch (Exception e) {
            Log.e(TAG, "Failed to finish recents animation", e);
            sendFinishCallback(finishCb);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /**
     * @see {{@link IRecentsAnimationController#setWillFinishToHome(boolean)}}.
     */
    public void setWillFinishToHome(boolean willFinishToHome) {
        transactBoolean(TRANSACTION_SET_WILL_FINISH_TO_HOME, willFinishToHome,
                "Failed to set overview reached state");
    }

    /**
     * @see IRecentsAnimationController#handOffAnimation
     */
    public void handOffAnimation(RemoteAnimationTarget[] targets, WindowAnimationState[] states) {
        if (mRemote == null) {
            return;
        }
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeTypedArray(targets, 0);
            data.writeTypedArray(states, 0);
            mRemote.transact(TRANSACTION_HAND_OFF_ANIMATION, data, null,
                    IBinder.FLAG_ONEWAY);
        } catch (RemoteException e) {
            Log.e(TAG, "Failed to hand off animation", e);
        } finally {
            data.recycle();
        }
    }

    /**
     * @see IRecentsAnimationController#detachNavigationBarFromApp
     */
    public void detachNavigationBarFromApp(boolean moveHomeToTop) {
        transactBoolean(TRANSACTION_DETACH_NAVIGATION_BAR_FROM_APP, moveHomeToTop,
                "Failed to detach the navigation bar from app");
    }

    private void transactBoolean(int code, boolean value, String errorMsg) {
        if (mRemote == null) {
            return;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeBoolean(value);
            mRemote.transact(code, data, reply, 0);
            reply.readException();
        } catch (RemoteException e) {
            Log.e(TAG, errorMsg, e);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private void sendFinishCallback(IResultReceiver finishCb) {
        try {
            finishCb.send(0, null);
        } catch (Exception ex) {
            // Local call, can ignore
        }
    }
}
