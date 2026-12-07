package com.bollshii.droidlink;

// Runs as the shell user (started by Shizuku): input that normal apps cannot inject.
interface IInputService {
    // Touch at display pixel x/y. action: 0 down, 1 up, 2 move.
    void touch(int action, float x, float y) = 1;
    // Android key event (KeyEvent action and key code).
    void key(int action, int keyCode, int metaState) = 2;
    // Text typed as key events of the virtual keyboard.
    void text(String text) = 3;
    // Mouse wheel at display pixel x/y.
    void scroll(float x, float y, float h, float v) = 4;
    // Game controller state: buttons (DroidLink bit order), sticks 0..65535, triggers 0..32767, hat 0 (none) or 1..8.
    void gamepad(int buttons, int lx, int ly, int rx, int ry, int lt, int rt, int hat) = 5;
    // Whether the controller is a real (UHID) gamepad of the system.
    boolean hasUhidGamepad() = 6;
    // Required by Shizuku to stop the service.
    void destroy() = 16777114;
}
