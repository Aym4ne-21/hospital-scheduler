package com.hospitalscheduler.ui;

import com.hospitalscheduler.service.*;
import com.hospitalscheduler.optimization.CanonicalScheduleSerializer;
import com.hospitalscheduler.optimization.DefaultFitnessEvaluator;
import com.hospitalscheduler.repository.ScheduleSnapshot;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.stage.Stage;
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
                var booking=data.getCurrentSchedule().getAppointments().get(0);
                data.toggleLock(booking.getRequest().getId());
                var first=data.saveCompletedRun("calendar-first");
                data.moveAppointment(booking.getRequest().getId(),booking.getTimeSlot().getStart().plusMinutes(15),new DefaultFitnessEvaluator());
                var second=data.saveCompletedRun("calendar-second");
                var picker=field(holder[0],"savedVersionsCombo",ComboBox.class);
                var load=(Button)holder[0].getRoot().lookup("#load-schedule");
                var calendar=field(holder[0],"calendarCanvas",WeekCalendarCanvas.class);
                for(var version:new ScheduleSnapshot.Stored[]{first.stored(),second.stored(),first.stored()}) {
                    picker.setValue(version); load.fire();
                    String actual=CanonicalScheduleSerializer.serialize(new com.hospitalscheduler.model.Schedule(calendar.getVisibleAppointments()));
                    var expected=version.id()==first.stored().id()?first.schedule():second.schedule();
                    if(!actual.equals(CanonicalScheduleSerializer.serialize(expected)))throw new AssertionError("Calendar did not load selected version");
                    if(picker.getValue()==null)throw new AssertionError("Loading cleared the version selection");
                }
                // A late completion event from an old run must not replace the chosen candidate.
                field(holder[0],"liveRunController",LiveRunController.class).triggerSingleRun();
                picker.setValue(second.stored());load.fire();
            });
            Thread.sleep(1300);
            onFx(()->{
                if(!data.getCompletedRun().orElseThrow().metadata().code().equals("calendar-second"))
                    throw new AssertionError("An old run overwrote the loaded candidate");
                field(holder[0],"btnExperiments",Button.class).fire();
                var lab=field(holder[0],"experimentLabController",ExperimentLabController.class);
                field(lab,"sizes",TextField.class).setText("2,6");
                var choices=field(lab,"algorithms",java.util.Map.class);
                choices.forEach((id,control)->((CheckBox)control).setSelected(id.equals("greedy.v1")));
                field(lab,"run",Button.class).fire();
            });
            Thread.sleep(2500);
            onFx(()->{
                var lab=field(holder[0],"experimentLabController",ExperimentLabController.class);
                var results=field(lab,"summaries",TableView.class);
                if(results.getItems().size()!=1)throw new AssertionError("Experiment summary did not finish: "+field(lab,"status",Label.class).getText());
                var size=field(lab,"instance",ComboBox.class);size.getSelectionModel().selectLast();
                if(results.getItems().size()!=1)throw new AssertionError("Instance filter did not update results");
                if(!field(lab,"status",Label.class).getText().contains("40 runs"))throw new AssertionError("Expected 20 seeds per size");
            });
            System.out.println("DESKTOP ACCEPTANCE PASS: English pages, race, locks, candidate switching, stale-run cancellation, 20-seed experiments");
        } finally {
            onFx(()->{if(holder[0]!=null)holder[0].shutdown();if(window[0]!=null)window[0].close();});
            Platform.exit();
        }
    }
}
