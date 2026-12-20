package fr.fabrice.multiace;
public final class PrintOptionsLogicTest {
 static int checks,failures;
 public static void main(String[] a){
  check("tout active","SET_PRINT_PREFERENCES FLOW_CALIBRATE=1 BED_LEVEL=1 TIME_LAPSE_CAMERA=1".equals(PrintOptionsLogic.command(new PrintOptionsLogic.Options(true,true,true))));
  check("tout coupe","SET_PRINT_PREFERENCES FLOW_CALIBRATE=0 BED_LEVEL=0 TIME_LAPSE_CAMERA=0".equals(PrintOptionsLogic.command(new PrintOptionsLogic.Options(false,false,false))));
  check("flow seul","SET_PRINT_PREFERENCES FLOW_CALIBRATE=1 BED_LEVEL=0 TIME_LAPSE_CAMERA=0".equals(PrintOptionsLogic.command(new PrintOptionsLogic.Options(true,false,false))));
  check("echec bloque si demande",PrintOptionsLogic.failureBlocks(new PrintOptionsLogic.Options(false,true,false)));
  check("echec ignore si rien demande",!PrintOptionsLogic.failureBlocks(new PrintOptionsLogic.Options(false,false,false)));
  System.out.println(checks+" verifications, "+failures+" echec(s)"); if(failures>0)System.exit(1);
 }
 static void check(String n,boolean ok){checks++; if(!ok){failures++; System.out.println("ECHEC "+n);}}
}
