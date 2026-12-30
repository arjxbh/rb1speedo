import club.midlife.rb1speed.DrivePeak;
public final class DrivePeakTest {
 static void check(boolean ok){if(!ok)throw new AssertionError();}
 static void parked(DrivePeak p,long from,long through){for(long t=from;t<=through;t+=1000)p.observe(0,true,t);}
 public static void main(String[] args){
  DrivePeak battery=new DrivePeak();
  battery.observe(50,false,0);battery.observe(1,true,1000);check(!battery.active());
  battery.observe(50,true,2000);check(battery.active()&&battery.maximumMph()==50);
  parked(battery,3000,183000);check(!battery.active());
  battery.observe(25,true,184000);check(battery.active()&&battery.maximumMph()==25);
  DrivePeak p=new DrivePeak();
  p.power(true);p.observe(1,true,1000);check(!p.active());p.observe(24,true,2000);check(p.active());
  p.observe(62.5,true,3000);p.observe(20,true,4000);p.observe(100,false,5000);p.observe(Double.NaN,true,6000);check(p.maximumMph()==62.5);
  parked(p,7000,200000);check(p.active());p.power(false);p.observe(12,true,201000);check(p.active());
  parked(p,202000,381000);check(p.active());p.observe(0,true,382000);check(!p.active()&&p.maximumMph()<0);
  p.power(true);p.observe(30,true,384000);check(p.maximumMph()==30);
  p.power(false);parked(p,385000,500000);p.observe(0,false,501000);parked(p,502000,650000);check(p.active());
  p.power(true);parked(p,651000,900000);check(p.active());p.power(false);parked(p,901000,1000000);
  p.observe(0,true,1010000);parked(p,1011000,1189000);check(p.active());p.observe(0,true,1190000);check(!p.active());
  p.restore(72,true);p.observe(0,true,1200000);p.restore(72,true);parked(p,1300000,1479000);check(p.active()&&p.maximumMph()==72);p.observe(0,true,1480000);check(!p.active());
  p.restore(Double.NaN,true);check(!p.active());
  DrivePeak trip=new DrivePeak();
  trip.observe(60,true,100,0);
  trip.observe(60,true,900,0); // repaint of the same fix
  check(trip.averageMph()<0 && trip.measuredMs()==0);
  trip.observe(60,true,1100,1000);
  trip.observe(0,true,3200,3000);
  trip.observe(0,true,5100,5000);
  check(trip.measuredMs()==5000 && Math.abs(trip.distanceMiles()-1.0/30)<1e-9);
  check(Math.abs(trip.averageMph()-24)<1e-9);
  trip.observe(60,true,11100,11000); // stale gap
  trip.observe(0,false,11300);
  trip.observe(60,true,11500,11400); // tracking resumed
  check(trip.measuredMs()==5000);
  DrivePeak restored=new DrivePeak();
  restored.restore(trip.maximumMph(),trip.active(),trip.distanceMiles(),trip.measuredMs());
  restored.observe(60,true,12000);
  check(Math.abs(restored.averageMph()-24)<1e-9 && restored.measuredMs()==5000);
  parked(restored,13000,193000);
  check(!restored.active() && restored.distanceMiles()==0 && restored.averageMph()<0);
  System.out.println("DrivePeak: all checks passed");
 }
}
