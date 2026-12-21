package com.sismics.docs.core.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.apache.commons.lang3.StringUtils;

import com.sismics.docs.core.model.jpa.File;
import com.sismics.util.EnvironmentUtil;

/**
 * Utilities to gain access to the storage directories used by the application.
 * 
 * @author jtremeaux
 */
public class DirectoryUtil {
    /**
     * Returns the base data directory.
     * 
     * @return Base data directory
     */
    public static Path getBaseDataDirectory() {
        Path baseDataDir = null;
        if (StringUtils.isNotBlank(EnvironmentUtil.getTeedyHome())) {
            // If the docs.home property is set then use it
            baseDataDir = Paths.get(EnvironmentUtil.getTeedyHome());
        } else if (EnvironmentUtil.isUnitTest()) {
            // For unit testing, use a temporary directory
            baseDataDir = Paths.get(System.getProperty("java.io.tmpdir"));
        } else {
            // We are in a webapp environment and nothing is specified, use the default directory for this OS
            if (EnvironmentUtil.isUnix()) {
                baseDataDir = Paths.get("/var/docs");
            } if (EnvironmentUtil.isWindows()) {
                baseDataDir = Paths.get(EnvironmentUtil.getWindowsAppData() + "\\VBear\\Docs");
            } else if (EnvironmentUtil.isMacOs()) {
                baseDataDir = Paths.get(EnvironmentUtil.getMacOsUserHome() + "/Library/VBear/Docs");
            }
        }

        if (baseDataDir != null && !Files.isDirectory(baseDataDir)) {
            try {
                Files.createDirectories(baseDataDir);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }

        return baseDataDir;
    }
    
    /**
     * Returns the database directory.
     * 
     * @return Database directory.
     */
    public static Path getDbDirectory() {
        return getDataSubDirectory("db");
    }

    /**
     * Returns the lucene indexes directory.
     * 
     * @return Lucene indexes directory.
     */
    public static Path getLuceneDirectory() {
        return getDataSubDirectory("lucene");
    }
    
    /**
     * Returns the storage directory.
     * 
     * @return Storage directory.
     */
    public static Path getStorageDirectory(File file) {
        if (!ConfigUtil.isFileEncrypt() && file != null) {
            if (file.getDocumentId() == null || file.getDocumentId().trim().isEmpty()) {
                return getDataSubDirectory("storage/" + file.getUserId() + "/" + file.getId());
            } else {
                Path twoLevelDir = getBaseDataDirectory().resolve("storage/" + file.getUserId() + "/" + file.getId());
                Path threeLevelDir = getBaseDataDirectory().resolve("storage/" + file.getUserId() + "/" + file.getDocumentId() + "/" + file.getId());
                if (Files.isDirectory(twoLevelDir) && !Files.isDirectory(threeLevelDir)) {
                    return twoLevelDir;
                }
                return getDataSubDirectory("storage/" + file.getUserId() + "/" + file.getDocumentId() + "/" + file.getId());
            }
        } else if (file != null && StringUtils.isNotBlank(file.getId())) {
            Path perFileDir = getBaseDataDirectory().resolve("storage/" + file.getId());
            if (Files.isDirectory(perFileDir)) {
                return perFileDir;
            }
            String fileName = file.getName();
            boolean isSafeFileName = StringUtils.isNotBlank(fileName)
                    && !fileName.contains("/")
                    && !fileName.contains("\\")
                    && !fileName.contains("..");
            if (isSafeFileName && Files.exists(getBaseDataDirectory().resolve("storage").resolve(fileName))) {
                return getDataSubDirectory("storage");
            }
            return getDataSubDirectory("storage/" + file.getId());
        } else {
            return getDataSubDirectory("storage");
        }
    }

    /**
     * Returns the target storage directory for creating a brand-new file or file version.
     * In encrypted mode, always isolates new files under storage/{fileId} to avoid collisions
     * with existing versions or legacy flat files sharing the same filename.
     *
     * @param file File entity being created
     * @return Storage directory
     */
    public static Path getCreateStorageDirectory(File file) {
        if (!ConfigUtil.isFileEncrypt()) {
            return getStorageDirectory(file);
        }
        if (file != null && StringUtils.isNotBlank(file.getId())) {
            return getDataSubDirectory("storage/" + file.getId());
        }
        return getDataSubDirectory("storage");
    }

    /**
     * Returns the target 3-level document storage directory when attaching an unencrypted file to a document.
     */
    public static Path getDocumentStorageDirectory(File file) {
        if (!ConfigUtil.isFileEncrypt() && file != null && file.getDocumentId() != null && !file.getDocumentId().trim().isEmpty()) {
            return getDataSubDirectory("storage/" + file.getUserId() + "/" + file.getDocumentId() + "/" + file.getId());
        }
        return getStorageDirectory(file);
    }

    /**
     * Returns the deleted storage directory.
     * 
     * @return Storage directory.
     */
    public static Path getDeleteStorageDirectory(File file) {
        if( !ConfigUtil.isFileEncrypt() && file!=null){
          if(  file.getDocumentId()==null || file.getDocumentId().trim().equals("") )
            return getDataSubDirectory("delete/storage"+"/"+file.getUserId()+"/"+file.getId());
          else{
            return getDataSubDirectory("delete/storage"+"/"+file.getUserId()+"/"+ file.getDocumentId()+"/"+file.getId());
          }
        } else if (file != null && StringUtils.isNotBlank(file.getId())) {
            Path perFileDir = getBaseDataDirectory().resolve("delete/storage/" + file.getId());
            if (Files.isDirectory(perFileDir)) {
                return perFileDir;
            }
            if (StringUtils.isNotBlank(file.getName()) && Files.exists(getBaseDataDirectory().resolve("delete/storage").resolve(file.getName()))) {
                return getDataSubDirectory("delete/storage");
            }
            return getDataSubDirectory("delete/storage/" + file.getId());
        } else {
            return getDataSubDirectory("delete/storage");
        }
    }
    
    /**
     * Returns the log directory.
     * 
     * @return Log directory.
     */
    public static Path getLogDirectory() {
        return getDataSubDirectory("log");
    }

    /**
     * Returns the theme directory.
     *
     * @return Theme directory.
     */
    public static Path getThemeDirectory() {
        return getDataSubDirectory("theme");
    }

    /**
     * Returns the plugins directory.
     *
     * @return Plugins directory.
     */
    public static Path getPluginDirectory() {
        return getDataSubDirectory("plugins");
    }

    /**
     * Returns the workflow DOCX templates directory.
     *
     * @return Workflow templates directory.
     */
    public static Path getWorkflowTemplatesDirectory() {
        return getDataSubDirectory("workflow_templates");
    }

    /**
     * Returns a subdirectory of the base data directory
     * 
     * @return Subdirectory
     */
    private static Path getDataSubDirectory(String subdirectory) {
        Path baseDataDir = getBaseDataDirectory();
        Path directory = baseDataDir.resolve(subdirectory);
        if (!Files.isDirectory(directory)) {
            try {
                Files.createDirectories(directory);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
        return directory;
    }
}
