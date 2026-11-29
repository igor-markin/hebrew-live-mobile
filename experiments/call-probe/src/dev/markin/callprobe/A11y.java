package dev.markin.callprobe;
import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;
public class A11y extends AccessibilityService {
    static volatile boolean on = false;
    @Override protected void onServiceConnected() { on = true; }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) {}
    @Override public void onInterrupt() {}
    @Override public boolean onUnbind(android.content.Intent i) { on = false; return super.onUnbind(i); }
}
