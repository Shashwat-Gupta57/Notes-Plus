package org.flexstudios.notes.plus;

import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

@Entity(tableName = "secrets", indices = {
        @Index({"vaultId", "dateTaken", "dateAdded"}),
        @Index("fileName"),
        @Index("albumId")
})
public class SecretEntity {
    @PrimaryKey(autoGenerate = true)
    private int id;
    private String fileName;
    private String originalPath;
    private long dateTaken;
    private long dateAdded;
    private boolean isVideo;
    private int vaultId;
    
    // New fields for Albums and Favourites
    private boolean isFavourite;
    private Integer albumId;
    private boolean syncedLocally;
    /**
     * SHA-256 of the plaintext, recorded while the file streams to Drive so it costs no
     * extra read. Null for items imported before this existed; those skip verification
     * rather than forcing a full re-read of the vault.
     */
    private String contentHash;
    /** Video length; 0 for photos and for videos not yet measured. */
    private long durationMs;
    /** When {@code dateTaken} was changed by hand; 0: it's the photo's own. Then it goes into the file when it leaves the vault. */
    private long dateEditedAt;

    public SecretEntity(String fileName, String originalPath, long dateTaken, long dateAdded, boolean isVideo, int vaultId) {
        this.fileName = fileName;
        this.originalPath = originalPath;
        this.dateTaken = dateTaken;
        this.dateAdded = dateAdded;
        this.isVideo = isVideo;
        this.vaultId = vaultId;
        this.isFavourite = false;
        this.albumId = null;
        this.syncedLocally = false;
    }

    public int getId() { return id; }
    public void setId(int id) { this.id = id; }
    public String getFileName() { return fileName; }
    public void setFileName(String fileName) { this.fileName = fileName; }
    public String getOriginalPath() { return originalPath; }
    public void setOriginalPath(String originalPath) { this.originalPath = originalPath; }
    public long getDateTaken() { return dateTaken; }
    public void setDateTaken(long dateTaken) { this.dateTaken = dateTaken; }
    public long getDateAdded() { return dateAdded; }
    public void setDateAdded(long dateAdded) { this.dateAdded = dateAdded; }
    public boolean isVideo() { return isVideo; }
    public void setVideo(boolean video) { isVideo = video; }
    public int getVaultId() { return vaultId; }
    public void setVaultId(int vaultId) { this.vaultId = vaultId; }

    public boolean isFavourite() { return isFavourite; }
    public void setFavourite(boolean favourite) { isFavourite = favourite; }
    public Integer getAlbumId() { return albumId; }
    public void setAlbumId(Integer albumId) { this.albumId = albumId; }
    public boolean isSyncedLocally() { return syncedLocally; }
    public void setSyncedLocally(boolean syncedLocally) { this.syncedLocally = syncedLocally; }
    public String getContentHash() { return contentHash; }
    public void setContentHash(String contentHash) { this.contentHash = contentHash; }
    public long getDurationMs() { return durationMs; }
    public void setDurationMs(long durationMs) { this.durationMs = durationMs; }
    public long getDateEditedAt() { return dateEditedAt; }
    public void setDateEditedAt(long dateEditedAt) { this.dateEditedAt = dateEditedAt; }
}