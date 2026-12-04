package com.bybobylab.recording;

import com.bybobylab.app.AppContext;
import com.bybobylab.app.Module;
import com.bybobylab.database.Migration;
import com.bybobylab.export.ExportService;
import com.bybobylab.mixer.MixerService;
import com.bybobylab.projects.ProjectIndex;
import com.bybobylab.projects.ProjectService;
import com.bybobylab.ui.Workspace;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The recording part of Byboby-lab: projects, the multitrack timeline, takes, the mixer, re-amping and export.
 *
 * <p>Services registered in the application context: {@link ProjectService} (also used by the practice
 * module to send takes into a project), {@link MixerService}, {@link ExportService}, {@link ReampService},
 * {@link WaveformCache} and {@link Studio}. Workspaces: RECORDING and PROJECTS.
 */
public final class RecordingModule implements Module {
    private static final Logger LOG = Logger.getLogger(RecordingModule.class.getName());
    /** Seconds between autosaves of a project with unsaved changes. */
    static final long AUTOSAVE_SECONDS = 60;

    private Studio studio;

    @Override public String id() { return "recording"; }

    @Override public List<Migration> migrations() { return ProjectIndex.MIGRATIONS; }

    @Override
    public void start(AppContext context) {
        ProjectService projects = new ProjectService(context.database(), context.settings(), context.events(), context.engine());
        context.register(ProjectService.class, projects);
        MixerService mixer = new MixerService(context.engine(), context.devices());
        context.register(MixerService.class, mixer);
        context.register(ExportService.class, new ExportService(context.engine()));
        context.register(ReampService.class, new ReampService(context.engine(), context.settings()));
        context.register(WaveformCache.class, new WaveformCache(context.engine(), context.executors().io(), context.paths().peaksCache()));
        studio = new Studio(context.engine(), context.devices(), context.settings(), context.events(), context.executors(), projects, mixer);
        context.register(Studio.class, studio);
        studio.startAutosave(AUTOSAVE_SECONDS);

        if (AppContext.demoMode()) {
            // demo mode only: a generated sample project in the private data folder, opened at once
            try {
                Path folder = DemoProject.ensure(projects, context.engine().description(), context.paths().home().resolve("Demo Projects"));
                projects.open(folder);
            } catch (Exception e) {
                LOG.log(Level.WARNING, "The demo project could not be created", e);
            }
        }
    }

    @Override
    public List<Workspace> createWorkspaces(AppContext context) {
        return List.of(new com.bybobylab.ui.recording.RecordingWorkspace(context), new com.bybobylab.ui.recording.ProjectsWorkspace(context));
    }

    @Override
    public void stop() {
        if (studio != null) studio.close();
    }
}
