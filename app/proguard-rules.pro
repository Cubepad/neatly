# Glance creates widget action callbacks by reflection (by class name, with a no-argument
# constructor), so R8 must keep them.
-keep class * implements androidx.glance.appwidget.action.ActionCallback { <init>(); }
