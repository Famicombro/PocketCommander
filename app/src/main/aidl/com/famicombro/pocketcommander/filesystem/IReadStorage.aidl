package com.famicombro.pocketcommander.filesystem;

import android.os.ParcelFileDescriptor;

interface IReadStorage {
    ParcelFileDescriptor list(in String[] parts, long device, long inode) = 1;
    ParcelFileDescriptor read(in String[] parts, long device, long inode) = 2;
    int uid() = 3;
    byte[] writeCommand(in byte[] request) = 4;
    void destroy() = 16777114;
}
