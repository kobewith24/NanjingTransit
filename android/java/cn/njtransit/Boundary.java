package cn.njtransit;

import java.util.Arrays;

/** Even-odd polygons for city masks and area access, in the original WGS84 coordinates. */
final class Boundary {
    private double[] xy=new double[32];
    private int size=0,begin=0;
    private double left=180,right=-180,top=90,bottom=-90;
    void moveTo(double x,double y) {
        begin=size;
        lineTo(x,y);
    }
    boolean started(){ return size!=0; }
    void lineTo(double x,double y) {
        if(size==xy.length)xy=Arrays.copyOf(xy,size*2);
        xy[size++]=x;xy[size++]=y;
        if(!Double.isNaN(x)) {
            left=Math.min(left,x);right=Math.max(right,x);top=Math.min(top,y);bottom=Math.max(bottom,y);
        }
    }
    void closePath() {
        if(size>begin)lineTo(xy[begin],xy[begin+1]);
        lineTo(Double.NaN,Double.NaN);
    }
    Boundary getBounds2D(){return this;}
    double getMinX(){return left;} double getMaxX(){return right;}
    double getMinY(){return top;} double getMaxY(){return bottom;}
    boolean contains(double x,double y){
        boolean hit=false;
        for(int i=2;i<size;i+=2) {
            double ax=xy[i-2],ay=xy[i-1],bx=xy[i],by=xy[i+1];
            if((ay>y)!=(by>y) && x < (bx-ax)*(y-ay)/(by-ay)+ax) hit=!hit;
        }
        return hit;
    }
    boolean intersects(double x,double y,double width,double height) {
        double r=x+width,b=y+height;
        if(contains(x,y)||contains(r,y)||contains(x,b)||contains(r,b))return true;
        for(int i=2;i<size;i+=2) {
            double ax=xy[i-2],ay=xy[i-1],bx=xy[i],by=xy[i+1];
            if(Double.isNaN(ax)||Double.isNaN(bx)||Math.max(ax,bx)<x||Math.min(ax,bx)>r
                    ||Math.max(ay,by)<y||Math.min(ay,by)>b)continue;
            if(ax>=x&&ax<=r&&ay>=y&&ay<=b)return true;
            double dx=bx-ax,dy=by-ay;
            if(Math.abs(dx*(y+b-2*ay)-dy*(x+r-2*ax)) <= Math.abs(dx)*height+Math.abs(dy)*width)
                return true;
        }
        return false;
    }
}
