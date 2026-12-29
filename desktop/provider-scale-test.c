#define _GNU_SOURCE
#include <wayland-server.h>
#include <wayland-server-protocol.h>
#include "fractional-scale-v1-server.h"
#include "viewporter-server.h"
#include "input-method-unstable-v2-server.h"
#include "virtual-keyboard-unstable-v1-server.h"
#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <signal.h>
#include <unistd.h>
#include <sys/socket.h>
#include <sys/wait.h>
#include <fcntl.h>
static struct wl_display *d;
static struct wl_resource *surface,*buffer,*frac,*view,*method,*output;
static int phase,done,mode,bs=1,dw,dh,iw,ih,retired;
static const int scales[]={120,180,240,120};
static void destroy(struct wl_client*c,struct wl_resource*r){(void)c;wl_resource_destroy(r);}
static void res_destroy(struct wl_resource*r){
 if(r==surface){
  surface=NULL;retired++;
  if(mode==2 && phase==2 && !done){
   // Re-enable completion alone, with no new surrounding text.
   zwp_input_method_v2_send_content_type(method,1,0);
   zwp_input_method_v2_send_done(method);
  }
  if(done)wl_display_terminate(d);
 }
 if(r==frac)frac=NULL;
 if(r==view)view=NULL;
}
static void noop_rect(struct wl_client*c,struct wl_resource*r,int32_t x,int32_t y,int32_t w,int32_t h){(void)c;(void)r;(void)x;(void)y;(void)w;(void)h;}
static void region_add(struct wl_client*c,struct wl_resource*r,int32_t x,int32_t y,int32_t w,int32_t h){noop_rect(c,r,x,y,w,h);iw=w;ih=h;}
static const struct wl_region_interface region_impl={.destroy=destroy,.add=region_add,.subtract=noop_rect};
static void make_region(struct wl_client*c,struct wl_resource*r,uint32_t id){(void)r;struct wl_resource*v=wl_resource_create(c,&wl_region_interface,1,id);wl_resource_set_implementation(v,&region_impl,NULL,NULL);}
static void attach(struct wl_client*c,struct wl_resource*r,struct wl_resource*b,int32_t x,int32_t y){(void)c;(void)r;assert(x==0&&y==0);buffer=b;}
static void set_region(struct wl_client*c,struct wl_resource*r,struct wl_resource*v){(void)c;(void)r;(void)v;}
static void scale(struct wl_client*c,struct wl_resource*r,int32_t n){(void)c;(void)r;bs=n;}
static void tr(struct wl_client*c,struct wl_resource*r,int32_t n){(void)c;(void)r;(void)n;}
static void capture(struct wl_shm_buffer*b,int expected){
 int w=wl_shm_buffer_get_width(b),h=wl_shm_buffer_get_height(b),stride=wl_shm_buffer_get_stride(b);assert(stride==w*4);
 wl_shm_buffer_begin_access(b); unsigned char *data=wl_shm_buffer_get_data(b);char name[80];snprintf(name,sizeof name,"pixels-%d-%d-%dx%d.raw",mode,phase,w,h);FILE*f=fopen(name,"wb");assert(f&&fwrite(data,1,(size_t)stride*h,f)==(size_t)stride*h);fclose(f);
 const uint32_t *p=(const uint32_t*)data;uint32_t bg=p[0];int minx=w,miny=h,maxx=0,maxy=0,n=0;
 for(int y=0;y<h;y++)for(int x=0;x<w;x++)if(p[y*w+x]!=bg){n++;if(x<minx)minx=x;if(x>maxx)maxx=x;if(y<miny)miny=y;if(y>maxy)maxy=y;}
 wl_shm_buffer_end_access(b);assert(n>0&&maxy>miny);
 printf("FRAME phase=%d requested=%d physical=%dx%d destination=%dx%d bufferscale=%d glyph_pixels=%d bbox=%d,%d-%d,%d\n",phase,expected,w,h,dw,dh,bs,n,minx,miny,maxx,maxy);fflush(stdout);
}
static void commit(struct wl_client*c,struct wl_resource*r){(void)c;(void)r;if(!buffer)return;struct wl_resource*b=buffer;buffer=NULL;struct wl_shm_buffer*shm=wl_shm_buffer_get(b);assert(shm);int w=wl_shm_buffer_get_width(shm),h=wl_shm_buffer_get_height(shm);
 int fractional=mode==0||mode==4, logical_w=mode==4?540:324,logical_h=mode==4?240:34;
 if(done){wl_buffer_send_release(b);wl_display_flush_clients(d);return;}
 int expected=fractional?scales[phase]:(mode==3?120:(phase==0?240:120));
 if(w==(logical_w*expected+119)/120 && h==(logical_h*expected+119)/120){
  if(fractional){assert(dw==logical_w&&dh==logical_h&&bs==1);}else{assert(bs==expected/120);}
  capture(shm,expected);phase++;
  if(mode==2 && phase==2){
      // Qt clears completion and spellcheck for ImhNoPredictiveText.
      // A hint-only commit must retire the popup without deactivation.
      zwp_input_method_v2_send_content_type(method,4,0);
      zwp_input_method_v2_send_done(method);}
  else if(phase==(fractional?4:mode==1?2:mode==2?3:1)){
      if(mode==2)assert(retired==1);
      done=1;
      zwp_input_method_v2_send_deactivate(method);
      zwp_input_method_v2_send_done(method);}
  else if(fractional){assert(frac);wp_fractional_scale_v1_send_preferred_scale(frac,scales[phase]);}
  else if(mode==1)wl_surface_send_preferred_buffer_scale(surface,1);
  else{assert(output);wl_output_send_scale(output,1);wl_output_send_done(output);}
 }
 wl_buffer_send_release(b);wl_display_flush_clients(d);
}
static const struct wl_surface_interface surface_impl={.destroy=destroy,.attach=attach,.damage=noop_rect,.set_opaque_region=set_region,.set_input_region=set_region,.commit=commit,.set_buffer_transform=tr,.set_buffer_scale=scale,.damage_buffer=noop_rect,.offset=NULL};
static void make_surface(struct wl_client*c,struct wl_resource*r,uint32_t id){surface=wl_resource_create(c,&wl_surface_interface,wl_resource_get_version(r),id);wl_resource_set_implementation(surface,&surface_impl,NULL,res_destroy);if(mode==1)wl_surface_send_preferred_buffer_scale(surface,2);if(mode==2&&output)wl_surface_send_enter(surface,output);}
static const struct wl_compositor_interface compositor_impl={.create_surface=make_surface,.create_region=make_region};
static void bind_compositor(struct wl_client*c,void*x,uint32_t v,uint32_t id){(void)x;struct wl_resource*r=wl_resource_create(c,&wl_compositor_interface,v,id);wl_resource_set_implementation(r,&compositor_impl,NULL,NULL);}
static void bind_seat(struct wl_client*c,void*x,uint32_t v,uint32_t id){(void)x;struct wl_resource*r=wl_resource_create(c,&wl_seat_interface,v,id);wl_resource_set_implementation(r,NULL,NULL,NULL);wl_seat_send_capabilities(r,0);}
static void bind_output(struct wl_client*c,void*x,uint32_t v,uint32_t id){(void)x;output=wl_resource_create(c,&wl_output_interface,v,id);wl_resource_set_implementation(output,NULL,NULL,NULL);wl_output_send_scale(output,2);wl_output_send_done(output);}
static const struct wp_fractional_scale_v1_interface frac_impl={.destroy=destroy};
static void new_frac(struct wl_client*c,struct wl_resource*r,uint32_t id,struct wl_resource*s){(void)r;assert(s==surface);frac=wl_resource_create(c,&wp_fractional_scale_v1_interface,1,id);wl_resource_set_implementation(frac,&frac_impl,NULL,res_destroy);wp_fractional_scale_v1_send_preferred_scale(frac,120);}
static const struct wp_fractional_scale_manager_v1_interface frac_mgr={.destroy=destroy,.get_fractional_scale=new_frac};
static void bind_frac(struct wl_client*c,void*x,uint32_t v,uint32_t id){(void)x;struct wl_resource*r=wl_resource_create(c,&wp_fractional_scale_manager_v1_interface,v,id);wl_resource_set_implementation(r,&frac_mgr,NULL,NULL);}
static void dest(struct wl_client*c,struct wl_resource*r,int32_t w,int32_t h){(void)c;(void)r;dw=w;dh=h;}
static const struct wp_viewport_interface view_impl={.destroy=destroy,.set_destination=dest};
static void new_view(struct wl_client*c,struct wl_resource*r,uint32_t id,struct wl_resource*s){(void)r;assert(s==surface);view=wl_resource_create(c,&wp_viewport_interface,1,id);wl_resource_set_implementation(view,&view_impl,NULL,res_destroy);}
static const struct wp_viewporter_interface view_mgr={.destroy=destroy,.get_viewport=new_view};
static void bind_view(struct wl_client*c,void*x,uint32_t v,uint32_t id){(void)x;struct wl_resource*r=wl_resource_create(c,&wp_viewporter_interface,v,id);wl_resource_set_implementation(r,&view_mgr,NULL,NULL);}
static const struct zwp_virtual_keyboard_v1_interface vk_impl={.destroy=destroy};
static void new_vk(struct wl_client*c,struct wl_resource*r,struct wl_resource*s,uint32_t id){(void)r;(void)s;struct wl_resource*v=wl_resource_create(c,&zwp_virtual_keyboard_v1_interface,1,id);wl_resource_set_implementation(v,&vk_impl,NULL,NULL);}
static const struct zwp_virtual_keyboard_manager_v1_interface vk_mgr={.create_virtual_keyboard=new_vk};
static void bind_vk(struct wl_client*c,void*x,uint32_t v,uint32_t id){(void)x;struct wl_resource*r=wl_resource_create(c,&zwp_virtual_keyboard_manager_v1_interface,v,id);wl_resource_set_implementation(r,&vk_mgr,NULL,NULL);}
static const struct zwp_input_popup_surface_v2_interface pop_impl={.destroy=destroy};
static void new_popup(struct wl_client*c,struct wl_resource*r,uint32_t id,struct wl_resource*s){(void)r;assert(s==surface);struct wl_resource*v=wl_resource_create(c,&zwp_input_popup_surface_v2_interface,1,id);wl_resource_set_implementation(v,&pop_impl,NULL,NULL);zwp_input_popup_surface_v2_send_text_input_rectangle(v,12,12,4,16);}
static const struct zwp_input_method_keyboard_grab_v2_interface grab_impl={.release=destroy};
static void grab(struct wl_client*c,struct wl_resource*r,uint32_t id){(void)r;struct wl_resource*v=wl_resource_create(c,&zwp_input_method_keyboard_grab_v2_interface,1,id);wl_resource_set_implementation(v,&grab_impl,NULL,NULL);}
static void method_commit(struct wl_client*c,struct wl_resource*r,uint32_t serial){(void)c;(void)r;(void)serial;}
static const struct zwp_input_method_v2_interface method_impl={.get_input_popup_surface=new_popup,.grab_keyboard=grab,.destroy=destroy,.commit=method_commit};
static void new_method(struct wl_client*c,struct wl_resource*r,struct wl_resource*s,uint32_t id){(void)r;(void)s;method=wl_resource_create(c,&zwp_input_method_v2_interface,1,id);wl_resource_set_implementation(method,&method_impl,NULL,NULL);zwp_input_method_v2_send_activate(method);zwp_input_method_v2_send_surrounding_text(method,"ki hoya ",8,8);
 // Mode 0 simulates Chromium with no assistance flags, mode 1 omits
 // content_type entirely and mode 2 starts with spellcheck alone.
 if(mode!=1)zwp_input_method_v2_send_content_type(method,(mode==0||mode==4)?0:mode==2?2:7,0);
 zwp_input_method_v2_send_done(method);}
static const struct zwp_input_method_manager_v2_interface method_mgr={.get_input_method=new_method,.destroy=destroy};
static void bind_method(struct wl_client*c,void*x,uint32_t v,uint32_t id){(void)x;struct wl_resource*r=wl_resource_create(c,&zwp_input_method_manager_v2_interface,v,id);wl_resource_set_implementation(r,&method_mgr,NULL,NULL);}
static int timeout(void*x){(void)x;fprintf(stderr,"TIMEOUT phase=%d mode=%d\n",phase,mode);wl_display_terminate(d);return 0;}
int main(int argc,char**argv){assert(argc==3);mode=atoi(argv[2]);assert(mode>=0&&mode<=4);d=wl_display_create();assert(d);assert(!wl_display_init_shm(d));wl_global_create(d,&wl_compositor_interface,mode==2?5:6,NULL,bind_compositor);wl_global_create(d,&wl_seat_interface,1,NULL,bind_seat);if(mode==2)wl_global_create(d,&wl_output_interface,2,NULL,bind_output);if(mode==0||mode==4){wl_global_create(d,&wp_fractional_scale_manager_v1_interface,1,NULL,bind_frac);wl_global_create(d,&wp_viewporter_interface,1,NULL,bind_view);}wl_global_create(d,&zwp_virtual_keyboard_manager_v1_interface,1,NULL,bind_vk);wl_global_create(d,&zwp_input_method_manager_v2_interface,1,NULL,bind_method);
 int fds[2];assert(!socketpair(AF_UNIX,SOCK_STREAM,0,fds));pid_t child=fork();assert(child>=0);if(!child){close(fds[0]);char fd[24];snprintf(fd,sizeof fd,"%d",fds[1]);setenv("WAYLAND_SOCKET",fd,1);execl(argv[1],argv[1],(char*)NULL);_exit(127);}close(fds[1]);assert(wl_client_create(d,fds[0]));struct wl_event_source*t=wl_event_loop_add_timer(wl_display_get_event_loop(d),timeout,NULL);wl_event_source_timer_update(t,20000);wl_display_run(d);kill(child,SIGTERM);int status;waitpid(child,&status,0);wl_display_destroy_clients(d);wl_display_destroy(d);printf("COMPLETE mode=%d frames=%d retired=%d\n",mode,phase,retired);return done&&retired?0:1;}
