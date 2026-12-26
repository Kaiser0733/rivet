package com.kaiser.rivet.shizuku

import android.os.Parcel
import android.os.Parcelable

internal class ShizukuShellResult(
    val exitCode: Int,
    val timedOut: Boolean,
    val cancelled: Boolean,
    val startError: String?,
) : Parcelable {
    override fun writeToParcel(dest: Parcel, flags: Int) {
        dest.writeInt(exitCode)
        dest.writeInt(if (timedOut) 1 else 0)
        dest.writeInt(if (cancelled) 1 else 0)
        dest.writeString(startError)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<ShizukuShellResult> {
        override fun createFromParcel(source: Parcel): ShizukuShellResult = ShizukuShellResult(
            source.readInt(),
            source.readInt() != 0,
            source.readInt() != 0,
            source.readString(),
        )

        override fun newArray(size: Int): Array<ShizukuShellResult?> = arrayOfNulls(size)
    }
}
