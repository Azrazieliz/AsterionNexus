package com.openlocal.office.core;

import android.webkit.WebResourceResponse;
import java.io.Closeable;
import java.io.IOException;

/** Existing Reader contract shared by complete and block-stream Word views. */
public interface WordFlow extends Closeable {
    int blockCount();
    String window(int start,int count)throws IOException;
    WebResourceResponse response(String path)throws IOException;
}
