package android.os;

/** Stub for compile-check only. */
public interface Parcelable {
    int describeContents();

    void writeToParcel(Parcel dest, int flags);
}
