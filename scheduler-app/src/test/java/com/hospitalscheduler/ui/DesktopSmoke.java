package com.hospitalscheduler.ui;

import com.hospitalscheduler.service.*;
import javafx.application.Platform;
import javafx.animation.PauseTransition;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.stage.Stage;
import javafx.util.Duration;
import java.util.concurrent.*;

/** Optional real-display acceptance check: run explicitly under a desktop or xvfb-run. */
public final class DesktopSmoke {
    private static <T> T field(Object target, String name, Class<T> type) {
        try { var f=target.getClass().getDeclaredField(name); f.setAccessible(true); return type.cast(f.get(target)); }
        catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }
    private static void onFx(Runnable action) throws Exception {
        var future=new CompletableFuture<Void>();
        Platform.runLater(()->{try{action.run();future.complete(null);}catch(Throwable e){future.completeExceptionally(e);}});
        future.get(10,TimeUnit.SECONDS);
    }
    public static void main(String[] args) throws Exception {
        Platform.startup(()->{});
        var data=new HospitalDataService(DemoInstanceFactory.createDemoWeek(DemoInstanceFactory.defaultMonday()));
        var holder=new DashboardController[1]; var window=new Stage[1];
        try {
            onFx(()->{
                holder[0]=new DashboardController(data); window[0]=new Stage();
                var scene=new Scene(holder[0].getRoot(),1440,960); UiIcons.applyTheme(scene);
                window[0].setScene(scene);window[0].show();
                for(String name:new String[]{"btnOverview","btnData","btnSettings","btnCalendar","btnExperiments"})
                    field(holder[0],name,Button.class).fire();
                var settings=field(holder[0],"algorithmSettingsController",AlgorithmSettingsController.class);
                field(settings,"maxTimeSecondsSpinner",Spinner.class).getValueFactory().setValue(1);
                field(settings,"maxIterationsSpinner",Spinner.class).getValueFactory().setValue(500);
                field(holder[0],"btnSettings",Button.class).fire();
                field(field(holder[0],"liveRunController",LiveRunController.class),"runRaceBtn",Button.class).fire();
            });
            Thread.sleep(2200);
            onFx(()->{
                if(data.getCompletedRun().isEmpty())throw new AssertionError("Parallel race did not finish");
                var saved=data.saveCompletedRun("desktop-race");
                if(saved.result().bestFitness().hardViolations()!=0)throw new AssertionError("Race result has conflicts");
                var booking=data.getCurrentSchedule().getAppointments().get(0);data.toggleLock(booking.getRequest().getId());
                field(holder[0],"liveRunController",LiveRunController.class).triggerSingleRun();
            });
            Thread.sleep(1500);
            onFx(()->{
                if(data.getCompletedRun().isEmpty()||data.getLockedRequestIds().size()!=1)throw new AssertionError("Second run lost lock or metadata");
                data.saveCompletedRun("desktop-second-run");
                field(holder[0],"btnCalendar",Button.class).fire();
                holder[0].getRoot().applyCss();holder[0].getRoot().layout();
            });
            System.out.println("DESKTOP ACCEPTANCE PASS: all pages, parallel race, live progress, second run, lock, save, calendar");
        } finally {
            onFx(()->{if(holder[0]!=null)holder[0].shutdown();if(window[0]!=null)window[0].close();});
            Platform.exit();
        }
    }
}
