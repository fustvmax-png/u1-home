package fr.fabrice.multiace;

/** Options avant impression U1 (dynamic flow, nivellement, timelapse). */
final class PrintOptionsLogic {
    static final class Options {
        final boolean flow; final boolean leveling; final boolean timelapse;
        Options(boolean f, boolean l, boolean t){flow=f;leveling=l;timelapse=t;}
        boolean any(){return flow||leveling||timelapse;}
    }
    private PrintOptionsLogic(){}
    static String command(Options o){
        if(o==null) o=new Options(false,false,false);
        return "SET_PRINT_PREFERENCES FLOW_CALIBRATE="+(o.flow?1:0)
            +" BED_LEVEL="+(o.leveling?1:0)
            +" TIME_LAPSE_CAMERA="+(o.timelapse?1:0);
    }
    /** Echec bloque seulement si une option demandee; sinon rien demande. */
    static boolean failureBlocks(Options o){return o!=null&&o.any();}
}
