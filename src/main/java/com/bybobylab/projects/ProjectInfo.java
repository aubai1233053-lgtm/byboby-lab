package com.bybobylab.projects;

import java.nio.file.Path;

/**
 * One row of the project browser: what the index knows about a project without opening it.
 *
 * @param folder        the project folder
 * @param name          display name
 * @param lastOpened    milliseconds since the epoch; 0 when never opened on this computer
 * @param modified      time of the last save
 * @param lengthSeconds length of the material at the last save
 * @param trackCount    number of tracks at the last save
 * @param available     false when the folder (or its project.json) is missing - deleted, moved or on a drive that is not connected
 */
public record ProjectInfo(Path folder, String name, long lastOpened, long modified, double lengthSeconds, int trackCount, boolean available) {}
