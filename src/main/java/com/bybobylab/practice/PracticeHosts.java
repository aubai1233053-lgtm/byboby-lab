package com.bybobylab.practice;

import com.bybobylab.app.AppContext;
import com.bybobylab.guitar.RigLibrary;
import com.bybobylab.guitar.RigService;
import com.bybobylab.library.LibraryService;
import com.bybobylab.playback.PlaybackService;
import com.bybobylab.projects.ProjectService;

/** Chooses the {@link PracticeHost} for the modules that are present. */
final class PracticeHosts {
    private PracticeHosts() {}

    static PracticeHost create(AppContext context) {
        return new IntegratedPracticeHost(context.engine(), context.settings(), context.executors(), context.find(LibraryService.class).orElse(null),
                context.find(PlaybackService.class).orElse(null), context.find(RigService.class).orElse(null), context.find(RigLibrary.class).orElse(null),
                context.find(ProjectService.class).orElse(null));
    }
}
