function leaderTriangleUV(point,vertices,indices,uvs,triangle){
 const a=indices[triangle]*2,b=indices[triangle+1]*2,c=indices[triangle+2]*2;
 const abx=vertices[b]-vertices[a],aby=vertices[b+1]-vertices[a+1];
 const acx=vertices[c]-vertices[a],acy=vertices[c+1]-vertices[a+1];
 const px=point.x-vertices[a],py=point.y-vertices[a+1];
 const area=abx*acy-aby*acx;
 if(Math.abs(area)<1e-8)return null;
 const wb=(px*acy-py*acx)/area,wc=(abx*py-aby*px)/area,wa=1-wb-wc;
 if(Math.min(wa,wb,wc)<-1e-6)return null;
 return [wa*uvs[a]+wb*uvs[b]+wc*uvs[c],wa*uvs[a+1]+wb*uvs[b+1]+wc*uvs[c+1]];
}

function leaderTexelAlpha(context,texture,u,v){
 const image=texture.getImage();
 const width=image.naturalWidth||image.width,height=image.naturalHeight||image.height;
 const x=u*width-.5,y=v*height-.5;
 const baseX=Math.floor(x),baseY=Math.floor(y);
 const left=Math.max(0,Math.min(width-1,baseX)),right=Math.max(0,Math.min(width-1,baseX+1));
 const top=Math.max(0,Math.min(height-1,baseY)),bottom=Math.max(0,Math.min(height-1,baseY+1));
 context.clearRect(0,0,2,2);
 context.drawImage(image,left,top,right-left+1,bottom-top+1,0,0,2,2);
 const pixels=context.getImageData(0,0,2,2).data;
 const fx=x-baseX,fy=y-baseY;
 return (pixels[3]*(1-fx)+pixels[7]*fx)*(1-fy)+(pixels[11]*(1-fx)+pixels[15]*fx)*fy;
}

function leaderPoseHits(skeleton,point,sampleAlpha){
 const hits=[],clipper=new spine.SkeletonClipping();
 for(const slot of skeleton.drawOrder){
  const attachment=slot.getAttachment();
  if(slot.bone.active&&attachment instanceof spine.ClippingAttachment){
   clipper.clipStart(slot,attachment);continue;
  }
  if(slot.bone.active&&skeleton.color.a*slot.color.a*(attachment?.color?.a||0)>0){
   let vertices,indices;
   if(attachment instanceof spine.RegionAttachment){
    vertices=new Float32Array(8);indices=spine.SkeletonRenderer.QUAD_TRIANGLES;
    attachment.computeWorldVertices(slot,vertices,0,2);
   }else if(attachment instanceof spine.MeshAttachment){
    vertices=new Float32Array(attachment.worldVerticesLength);indices=attachment.triangles;
    attachment.computeWorldVertices(slot,0,vertices.length,vertices,0,2);
   }
   const region=attachment.region;
   if(vertices&&region?.texture){
    let uvs=attachment.uvs;
    if(clipper.isClipping()){
     clipper.clipTrianglesUnpacked(vertices,indices,indices.length,uvs);
     vertices=clipper.clippedVertices;indices=clipper.clippedTriangles;uvs=clipper.clippedUVs;
    }
    for(let triangle=0;triangle<indices.length;triangle+=3){
     const uv=leaderTriangleUV(point,vertices,indices,uvs,triangle);
     if(uv&&sampleAlpha(region.texture,...uv)>0){
      hits.push({name:region.name,slot:slot.data.name});break;
     }
    }
   }
  }
  clipper.clipEndWithSlot(slot);
 }
 return hits.reverse();
}

function leaderCanvasHits(player,event,sampleAlpha){
 const canvas=player.canvas,box=canvas.getBoundingClientRect();
 if(!box.width||!box.height)return [];
 const point=new spine.Vector3((event.clientX-box.left)*canvas.width/box.width,
  (event.clientY-box.top)*canvas.height/box.height,0);
 player.sceneRenderer.camera.screenToWorld(point,canvas.width,canvas.height);
 return leaderPoseHits(player.skeleton,point,sampleAlpha);
}
