// SPDX-License-Identifier: GPL-3.0-only
package org.libsdl.app;

import android.view.KeyEvent;
import android.view.MotionEvent;
import org.emergencenative.host.ButtonMap;

/** SDL sorts axes per device. Use that actual list, including the Thor's BRAKE/GAS pair. */
public final class TriggerMap {
    private static volatile ButtonMap map = new ButtonMap(null);
    public static void set(ButtonMap next) { map = next; }

    private static int code(int axis) {
        if (axis == MotionEvent.AXIS_LTRIGGER || axis == MotionEvent.AXIS_BRAKE) return 104;
        if (axis == MotionEvent.AXIS_RTRIGGER || axis == MotionEvent.AXIS_GAS) return 105;
        return 0;
    }

    private static int index(SDLJoystickHandler.SDLJoystick pad, int key) {
        for (int i = 0; i < pad.axes.size(); i++)
            if (code(pad.axes.get(i).getAxis()) == key) return i;
        return -1;
    }

    public static boolean key(KeyEvent e, int mapped) {
        int raw = e.getKeyCode();
        if (raw != 104 && raw != 105 && mapped != 104 && mapped != 105) return false;
        SDLJoystickHandler handler = SDLControllerManager.mJoystickHandler;
        SDLJoystickHandler.SDLJoystick pad = handler == null ? null : handler.getJoystick(e.getDeviceId());
        if (pad == null) return false;
        // Some controllers also report digital edges for the same analog trigger.
        if ((raw == 104 || raw == 105) && index(pad, raw) >= 0) return true;
        if (mapped != 104 && mapped != 105) return false;
        int i = index(pad, mapped);
        if (i < 0) return false;
        SDLControllerManager.onNativeJoy(pad.device_id, i, e.getAction() == KeyEvent.ACTION_DOWN ? 1f : -1f);
        return true;
    }

    static void axis(SDLJoystickHandler.SDLJoystick pad, int i, float value) {
        int raw = code(pad.axes.get(i).getAxis());
        if (raw == 0) {
            SDLControllerManager.onNativeJoy(pad.device_id, i, value);
            return;
        }
        if (index(pad, raw) != i) return;
        int mapped = map.translate(raw);
        if (mapped == 104 || mapped == 105) {
            int dest = mapped == raw ? i : index(pad, mapped);
            if (dest >= 0) SDLControllerManager.onNativeJoy(pad.device_id, dest, value);
            return;
        }
        // SDL values run from -1 to +1. Press at 55%, release below 35%.
        int bit = 1 << (raw - 104);
        boolean held = (pad.triggerButtons & bit) != 0;
        if (!held && value >= .10f) {
            pad.triggerButtons |= bit;
            SDLControllerManager.onNativePadDown(pad.device_id, mapped, 0);
        } else if (held && value <= -.30f) {
            pad.triggerButtons &= ~bit;
            SDLControllerManager.onNativePadUp(pad.device_id, mapped, 0);
        }
    }
}
