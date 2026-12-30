package io.github.mariepop13.auvlo.skydive;

import android.app.Activity;
import android.graphics.Rect;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import android.widget.EditText;
import android.widget.LinearLayout;

// Runs in the instrumentation APK's process, without the target APK's Kotlin runtime.
public final class RichEditorActivity extends Activity {
    static final int TITLE = 1, BODY = 2, NEXT = 3;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        // Keep all editors away from the status bar on edge-to-edge displays.
        form.setGravity(Gravity.CENTER_VERTICAL);
        EditText first = editor("Test editor", InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        first.setId(TITLE);
        form.addView(first);
        EditText body = editor("Body", InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        body.setId(BODY);
        body.setAccessibilityDelegate(virtualField(body));
        form.addView(body);
        EditText next = editor("Next field", InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        next.setId(NEXT);
        form.addView(next);
        form.addView(editor("Password", InputType.TYPE_TEXT_VARIATION_PASSWORD));
        setContentView(form);
        first.requestFocus();
    }

    private EditText editor(String hint, int flags) {
        EditText field = new EditText(this);
        field.setHint(hint);
        field.setInputType(InputType.TYPE_CLASS_TEXT | flags);
        field.setShowSoftInputOnFocus(false);
        field.setImportantForAutofill(EditText.IMPORTANT_FOR_AUTOFILL_NO);
        return field;
    }

    // The real EditText owns the keyboard connection. Accessibility sees a focused
    // scroll container and an unfocused virtual text child, as in rich-text editors.
    private View.AccessibilityDelegate virtualField(EditText first) {
        return new View.AccessibilityDelegate() {
            @Override public AccessibilityNodeProvider getAccessibilityNodeProvider(View host) {
                return new AccessibilityNodeProvider() {
                    @Override public AccessibilityNodeInfo createAccessibilityNodeInfo(int id) {
                        AccessibilityNodeInfo node = AccessibilityNodeInfo.obtain(first);
                        first.onInitializeAccessibilityNodeInfo(node);
                        if (id == HOST_VIEW_ID) {
                            node.setClassName("android.widget.ScrollView");
                            node.setEditable(false);
                            node.setInputType(InputType.TYPE_NULL);
                            node.setText(null);
                            node.addChild(first, 1);
                        } else if (id == 1) {
                            node.setSource(first, 1);
                            node.setParent(first);
                            node.setFocused(false);
                            node.setText(first.getText());
                            node.setBoundsInParent(new Rect(0, 0, first.getWidth(), first.getHeight()));
                        } else return null;
                        return node;
                    }

                    @Override public AccessibilityNodeInfo findFocus(int focus) {
                        return focus == AccessibilityNodeInfo.FOCUS_INPUT && first.hasFocus()
                            ? createAccessibilityNodeInfo(HOST_VIEW_ID) : null;
                    }
                };
            }
        };
    }
}
