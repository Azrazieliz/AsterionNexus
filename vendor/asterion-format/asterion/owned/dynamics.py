"""Owned E04 articulated motion, cloth constraints and periodic shooting.

Native geometry, units, correspondence and force laws remain explicit. Learned
motion proposals supply goals/forces; these solvers enforce their actual
geometric and mechanical consequences rather than substituting canned motion.
"""
from __future__ import annotations

from copy import deepcopy
from dataclasses import dataclass
from fractions import Fraction
import math
import numpy as np

from .contracts import OwnedFault
from .dsp import exact_time


def finite_array(value, shape=None):
    value=np.asarray(value,dtype=np.float64)
    if not np.isfinite(value).all() or shape is not None and value.shape!=shape:
        raise OwnedFault("invalid_dynamics","Actual mechanical field has an invalid extent or nonfinite value")
    return value


def quaternion(value):
    value=finite_array(value,(4,))
    size=float(np.linalg.norm(value))
    if size<=1e-14:
        raise OwnedFault("invalid_rotation","Zero quaternion cannot represent an actual orientation")
    return value/size


def qmul(left,right):
    a,b=quaternion(left),quaternion(right)
    return quaternion(np.r_[a[3]*b[:3]+b[3]*a[:3]+np.cross(a[:3],b[:3]),a[3]*b[3]-np.dot(a[:3],b[:3])])


def qexp(value):
    value=finite_array(value,(3,))
    angle=float(np.linalg.norm(value))
    if angle<1e-10:
        coefficient=.5-angle*angle/48
    else:
        coefficient=math.sin(angle/2)/angle
    return quaternion(np.r_[value*coefficient,math.cos(angle/2)])


def qlog(value):
    value=quaternion(value)
    if value[3]<0:
        value=-value
    size=float(np.linalg.norm(value[:3]))
    return 2*value[:3] if size<1e-12 else value[:3]*(2*math.atan2(size,value[3])/size)


def rotation_matrix(value):
    x,y,z,w=quaternion(value)
    return np.array([[1-2*(y*y+z*z),2*(x*y-z*w),2*(x*z+y*w)],
        [2*(x*y+z*w),1-2*(x*x+z*z),2*(y*z-x*w)],
        [2*(x*z-y*w),2*(y*z+x*w),1-2*(x*x+y*y)]],dtype=np.float64)


def forward_kinematics(joints, local_rotations, root_translation):
    rotations=finite_array(local_rotations,(len(joints),4))
    root=finite_array(root_translation,(3,))
    matrices=[]
    ids=set()
    for index,joint in enumerate(joints):
        identity=joint["id"]
        if identity in ids:
            raise OwnedFault("invalid_rig","Actual articulated joint identity is repeated")
        ids.add(identity)
        parent=joint.get("parent")
        if parent is not None and (type(parent) is not int or not 0<=parent<index):
            raise OwnedFault("invalid_rig","Articulated parents must precede their children")
        local=np.eye(4)
        scale=finite_array(joint["scale"],(3,))
        if (scale<=0).any():
            raise OwnedFault("invalid_rig","Actual joint scale must be positive")
        local[:3,:3]=rotation_matrix(rotations[index])@np.diag(scale)
        local[:3,3]=finite_array(joint["translation"],(3,))
        matrix=local if parent is None else matrices[parent]@local
        if parent is None:
            matrix[:3,3]+=root
        matrices.append(matrix)
    return np.asarray(matrices)


def skin(components,joints,local_rotations,root_translation,inverse_bind,budget):
    world=forward_kinematics(joints,local_rotations,root_translation)
    inverse=finite_array(inverse_bind,(len(joints),4,4))
    transforms=world@inverse
    result=[]
    for component in components:
        vertices=finite_array(component["vertices"])
        source_indices=component["joint_indices"]
        source_weights=component["weights"]
        if vertices.ndim!=2 or vertices.shape[1]!=3 or len(source_indices)!=len(vertices) or len(source_weights)!=len(vertices):
            raise OwnedFault("invalid_rig","Actual skin weights/joint indices are not a normalized declared skin")
        deformed=np.zeros((len(vertices),4))
        for index,(palette,values) in enumerate(zip(source_indices,source_weights)):
            if len(palette)==0 or len(palette)!=len(values) or any(not isinstance(value,(int,np.integer)) or isinstance(value,(bool,np.bool_)) for value in palette):
                raise OwnedFault("invalid_rig","Actual native joint influence rows are not paired")
            palette=np.asarray(palette,dtype=np.int64);weights=finite_array(values,(len(palette),))
            if (palette<0).any() or (palette>=len(joints)).any() or (weights<0).any() or not math.isclose(math.fsum(weights),1,rel_tol=0,abs_tol=1e-8):
                raise OwnedFault("invalid_rig","Complete actual skin influences must be normalized against existing joints")
            budget.charge(work=len(palette)*16)
            deformed[index]=np.einsum("ijk,k,i->j",transforms[palette],np.r_[vertices[index],1.],weights)
        if not np.allclose(deformed[:,3],1,rtol=0,atol=1e-7):
            raise OwnedFault("invalid_transform","Actual skin transform changed homogeneous position weight")
        result.append({**component,"vertices":deformed[:,:3],"source_vertices":vertices,"skin_transforms":transforms})
    return result


def inverse_kinematics(joints, initial_rotations, root_translation, goals, *, budget, maximum_iterations,
                       damping, difference_step, rotation_step, position_tolerance, orientation_tolerance):
    """Damped geometric inverse kinematics with limits and accepted line steps."""
    if min(maximum_iterations,damping,difference_step,rotation_step,position_tolerance,orientation_tolerance)<=0:
        raise OwnedFault("invalid_solver","IK work and numerical domains must be positive")
    rotations=np.asarray([quaternion(q) for q in initial_rotations])
    rest=np.asarray([quaternion(joint["rotation"]) for joint in joints])
    ids={joint["id"]:index for index,joint in enumerate(joints)}
    variables=[]
    for index,joint in enumerate(joints):
        for axis in joint.get("degreesOfFreedom",()):
            vector=finite_array(axis["axis"],(3,))
            if not math.isclose(float(np.linalg.norm(vector)),1,rel_tol=0,abs_tol=1e-8) or axis["minimum"]>axis["maximum"]:
                raise OwnedFault("invalid_rig","Articulated degree of freedom requires actual normalized axis and limits")
            variables.append((index,vector,float(axis["minimum"]),float(axis["maximum"])))
    if not variables or not goals:
        raise OwnedFault("inapplicable_ik","Retargeting requires actual articulated freedoms and native targets")
    def residual(candidate):
        world=forward_kinematics(joints,candidate,root_translation)
        rows=[]
        violations=[]
        for goal in goals:
            if goal["joint"] not in ids or goal.get("frame")!="world" or goal.get("units")!="m":
                raise OwnedFault("incompatible_frame","Retarget target must bind an actual joint in the explicit metre world frame")
            index=ids[goal["joint"]]
            point=world[index]@np.r_[finite_array(goal.get("localPoint",[0,0,0]),(3,)),1]
            if "position" in goal:
                error=finite_array(goal["position"],(3,))-point[:3]
                rows.extend(error*math.sqrt(goal.get("weight",1)))
                violations.append(float(np.linalg.norm(error))/position_tolerance)
            if "orientation" in goal:
                # Polar decomposition removes explicit positive joint scales.
                u,_,v=np.linalg.svd(world[index,:3,:3])
                r=u@v
                target=rotation_matrix(goal["orientation"])
                skew=(target@r.T-r@target.T)/2
                error=np.array([skew[2,1],skew[0,2],skew[1,0]])
                trace=float(np.trace(target@r.T))
                angle=math.acos(min(1,max(-1,(trace-1)/2)))
                if angle>1e-8 and np.linalg.norm(error)>1e-12:
                    error*=angle/np.linalg.norm(error)
                elif angle>math.pi-1e-5:
                    eigenvalues,eigenvectors=np.linalg.eigh((target@r.T+np.eye(3))/2)
                    error=eigenvectors[:,int(eigenvalues.argmax())]*angle
                rows.extend(error*math.sqrt(goal.get("orientationWeight",1)))
                violations.append(angle/orientation_tolerance)
        return finite_array(rows),max(violations,default=0)
    def apply(candidate,step):
        result=candidate.copy()
        for increment,(index,axis,minimum,maximum) in zip(step,variables):
            delta=qlog(qmul(np.r_[-rest[index,:3],rest[index,3]],result[index]))
            present=float(np.dot(delta,axis))
            limited=min(maximum,max(minimum,present+float(increment)))-present
            result[index]=qmul(result[index],qexp(axis*limited))
        return result
    trace=[]
    for iteration in range(maximum_iterations):
        error,violation=residual(rotations)
        if violation<=1:
            return {"rotations":rotations,"root_translation":finite_array(root_translation,(3,)),"trace":trace,"converged":True,"constraint_ratio":violation}
        budget.charge(work=len(variables)*len(goals)*len(joints)*128)
        jacobian=np.empty((len(error),len(variables)))
        for index in range(len(variables)):
            step=np.zeros(len(variables));step[index]=difference_step
            high,_=residual(apply(rotations,step));low,_=residual(apply(rotations,-step))
            jacobian[:,index]=(high-low)/(2*difference_step)
        # Solve the damped augmented least-squares system directly. Squaring
        # the Jacobian into normal equations discards the conditioning needed
        # by precise contact targets, including the checkpoint's near-parallel
        # two-knuckle counterexample. Retain the actual singular spectrum and
        # do not confuse a small algebraic residual with positional fidelity.
        augmented=np.vstack((jacobian,math.sqrt(damping)*np.eye(len(variables))))
        right=np.r_[-error,np.zeros(len(variables))]
        step,_,rank,spectrum=np.linalg.lstsq(augmented,right,rcond=None)
        if rank<len(variables) or not np.isfinite(step).all() or not len(spectrum) or spectrum[-1]<=0:
            raise OwnedFault("singular_constraint", "Actual IK system has unresolved articulated directions",
                rank=int(rank),degrees=len(variables),singular_values=spectrum.tolist())
        condition=float(spectrum[0]/spectrum[-1])
        maximum=float(np.max(np.abs(step),initial=0))
        if maximum>rotation_step:
            step*=rotation_step/maximum
        accepted=False
        for level in range(16):
            proposal=apply(rotations,step*(.5**level))
            updated,next_violation=residual(proposal)
            if float(updated@updated)<float(error@error):
                rotations=proposal;accepted=True
                trace.append({"iteration":iteration,"residual":float(updated@updated),"constraint_ratio":next_violation,
                    "stepScale":.5**level,"solver":"augmented-svd-least-squares","condition":condition,"rank":int(rank)})
                break
        if not accepted:
            damping*=4
    error,violation=residual(rotations)
    return {"rotations":rotations,"root_translation":finite_array(root_translation,(3,)),"trace":trace,"converged":False,
        "constraint_ratio":violation,"residual":error,"status":"constraint-frontier-requires-correction"}


@dataclass
class Constraint:
    identity: str
    indices: tuple[int,...]
    kind: str
    rest: object
    compliance: float
    multiplier: float=0

    def value_gradient(self, positions):
        selected=positions[list(self.indices)]
        if self.kind=="distance":
            difference=selected[0]-selected[1];distance=float(np.linalg.norm(difference))
            if distance<=1e-14:
                raise OwnedFault("singular_constraint","Coincident vertices have no supported distance direction",constraint=self.identity)
            direction=difference/distance
            return distance-float(self.rest),np.asarray([direction,-direction])
        if self.kind=="volume":
            a,b,c,d=selected
            ga=-np.cross(c-b,d-b)/6;gb=np.cross(c-a,d-a)/6;gc=np.cross(d-a,b-a)/6;gd=np.cross(b-a,c-a)/6
            value=float(np.dot(b-a,np.cross(c-a,d-a)))/6-float(self.rest)
            return value,np.asarray([ga,gb,gc,gd])
        if self.kind in ("warp","weft","shear"):
            inverse=finite_array(self.rest["inverse_rest"],(2,2))
            matrix=np.stack((selected[1]-selected[0],selected[2]-selected[0]),axis=1)@inverse
            u,v=matrix[:,0],matrix[:,1]
            gradients=np.vstack((-inverse.sum(0),inverse))
            if self.kind=="warp":
                return float(u@u)-1,2*gradients[:,0,None]*u
            if self.kind=="weft":
                return float(v@v)-1,2*gradients[:,1,None]*v
            return float(u@v),gradients[:,0,None]*v+gradients[:,1,None]*u
        if self.kind=="bend":
            # Exact differentiation of the actual oriented dihedral expression;
            # PyTorch is used here solely as a general mathematical library.
            import torch
            with torch.inference_mode(False), torch.enable_grad():
                values=torch.tensor(selected,dtype=torch.float64,requires_grad=True)
                edge=values[1]-values[0]
                first=torch.linalg.cross(edge,values[2]-values[0]);second=torch.linalg.cross(values[3]-values[0],edge)
                if min(float(first.detach().norm()),float(second.detach().norm()),float(edge.detach().norm()))<=1e-14:
                    raise OwnedFault("singular_constraint","A bending hinge has degenerate actual faces",constraint=self.identity)
                first=first/first.norm();second=second/second.norm();axis=edge/edge.norm()
                angle=torch.atan2(torch.dot(torch.linalg.cross(first,second),axis),torch.dot(first,second))
                rest=float(self.rest)
                value=torch.atan2(torch.sin(angle-rest),torch.cos(angle-rest))
                gradient=torch.autograd.grad(value,values)[0]
                return float(value.detach()),gradient.detach().numpy()
        raise OwnedFault("unsupported_constraint","Unknown actual mechanical constraint",kind=self.kind)


def closest_triangle(point, vertices):
    """Closest Euclidean point with exact barycentric Voronoi cases."""
    a,b,c=vertices;ab=b-a;ac=c-a;ap=point-a;d1=ab@ap;d2=ac@ap
    if d1<=0 and d2<=0:return a,np.array([1.,0,0])
    bp=point-b;d3=ab@bp;d4=ac@bp
    if d3>=0 and d4<=d3:return b,np.array([0.,1,0])
    vc=d1*d4-d3*d2
    if vc<=0 and d1>=0 and d3<=0:
        v=d1/(d1-d3);return a+v*ab,np.array([1-v,v,0])
    cp=point-c;d5=ab@cp;d6=ac@cp
    if d6>=0 and d5<=d6:return c,np.array([0.,0,1])
    vb=d5*d2-d1*d6
    if vb<=0 and d2>=0 and d6<=0:
        w=d2/(d2-d6);return a+w*ac,np.array([1-w,0,w])
    va=d3*d6-d5*d4
    if va<=0 and d4-d3>=0 and d5-d6>=0:
        w=(d4-d3)/((d4-d3)+(d5-d6));return b+w*(c-b),np.array([0,1-w,w])
    denominator=va+vb+vc
    if abs(float(denominator))<=1e-28:
        raise OwnedFault("singular_contact","Actual contact triangle is degenerate")
    v=vb/denominator;w=vc/denominator
    return a+ab*v+ac*w,np.array([1-v-w,v,w])


def segment_triangle(start,end,triangle,tolerance=1e-12):
    direction=end-start;edge1=triangle[1]-triangle[0];edge2=triangle[2]-triangle[0]
    cross=np.cross(direction,edge2);det=float(edge1@cross)
    if abs(det)<=tolerance:return None
    inverse=1/det;offset=start-triangle[0];u=float(offset@cross)*inverse
    if not -tolerance<=u<=1+tolerance:return None
    cross2=np.cross(offset,edge1);v=float(direction@cross2)*inverse
    if v<-tolerance or u+v>1+tolerance:return None
    time=float(edge2@cross2)*inverse
    return (time,np.array([1-u-v,u,v])) if 0<=time<=1 else None


class XPBD:
    def __init__(self,positions,velocities,masses,constraints,*,triangles=(),thickness,friction):
        self.positions=finite_array(positions).copy();self.velocities=finite_array(velocities,self.positions.shape).copy()
        if self.positions.ndim!=2 or self.positions.shape[1]!=3 or thickness<=0 or not 0<=friction:
            raise OwnedFault("invalid_dynamics","Actual cloth extent/contact parameters are invalid")
        masses=finite_array(masses,(len(self.positions),))
        if (masses<0).any():raise OwnedFault("invalid_dynamics","Mass cannot be negative")
        self.inverse_mass=np.divide(1,masses,out=np.zeros_like(masses),where=masses>0)
        self.constraints=deepcopy(list(constraints));self.thickness=thickness;self.friction=friction
        self.triangles=np.asarray(triangles,dtype=np.int64).reshape(-1,3)
        if (self.triangles<0).any() or (self.triangles>=len(masses)).any():
            raise OwnedFault("invalid_topology","Cloth contact topology refers to absent vertices")
        if len({c.identity for c in self.constraints})!=len(self.constraints) or any(c.compliance<0 or any(i<0 or i>=len(masses) for i in c.indices) for c in self.constraints):
            raise OwnedFault("invalid_constraint","Actual constraints repeat or have invalid material compliance")

    def state(self):
        return {"positions":self.positions.copy(),"velocities":self.velocities.copy(),"multipliers":[c.multiplier for c in self.constraints]}

    def restore(self,state):
        self.positions=finite_array(state["positions"],self.positions.shape).copy()
        self.velocities=finite_array(state["velocities"],self.velocities.shape).copy()
        if len(state["multipliers"])!=len(self.constraints):raise OwnedFault("invalid_continuation","Mechanical constraint continuation changed")
        for constraint,value in zip(self.constraints,state["multipliers"]):constraint.multiplier=float(value)

    def _contacts(self,previous,colliders,budget):
        contacts=[]
        for index,position in enumerate(self.positions):
            if self.inverse_mass[index]==0:continue
            for collider in colliders:
                budget.charge(work=64)
                if collider["kind"]=="plane":
                    normal=finite_array(collider["normal"],(3,));norm=float(np.linalg.norm(normal))
                    if not math.isclose(norm,1,rel_tol=0,abs_tol=1e-8):raise OwnedFault("invalid_contact","Plane normal is not a normalized actual frame")
                    distance=float(position@normal)-float(collider["offset"])-self.thickness
                    if distance<0:contacts.append(((index,),np.asarray([normal]),distance,collider["id"]))
                elif collider["kind"]=="sphere":
                    difference=position-finite_array(collider["center"],(3,));distance=float(np.linalg.norm(difference))
                    if distance<=1e-14:raise OwnedFault("singular_contact","Particle at sphere center has no supported contact direction")
                    gap=distance-float(collider["radius"])-self.thickness
                    if gap<0:contacts.append(((index,),np.asarray([difference/distance]),gap,collider["id"]))
                elif collider["kind"]=="triangles":
                    vertices=finite_array(collider["vertices"])
                    for face in collider["triangles"]:
                        triangle=vertices[face];point,_=closest_triangle(position,triangle)
                        difference=position-point;distance=float(np.linalg.norm(difference))
                        normal=np.cross(triangle[1]-triangle[0],triangle[2]-triangle[0]);norm=float(np.linalg.norm(normal))
                        if norm<=1e-14:raise OwnedFault("singular_contact","Rigid contact face is degenerate")
                        normal/=norm
                        crossing=segment_triangle(previous[index],position,triangle)
                        if distance<self.thickness or crossing is not None:
                            side=1 if (previous[index]-triangle[0])@normal>=0 else -1
                            normal*=side
                            contacts.append(((index,),np.asarray([normal]),float((position-point)@normal)-self.thickness,collider["id"]))
                else:raise OwnedFault("unsupported_contact","Unknown native collision geometry")
        # Swept broad-phase boxes retain fast crossings. Candidate pairs are
        # exact vertex/face tests; adjacent topology is never self-collided.
        for face_index,face in enumerate(self.triangles):
            swept=np.concatenate((previous[face],self.positions[face]),axis=0)
            lower=swept.min(0)-self.thickness;upper=swept.max(0)+self.thickness
            vertex_lower=np.minimum(previous,self.positions);vertex_upper=np.maximum(previous,self.positions)
            possible=np.flatnonzero(np.all(vertex_upper>=lower,axis=1)&np.all(vertex_lower<=upper,axis=1))
            for index in possible:
                if index in face:continue
                budget.charge(work=256)
                triangle=self.positions[face];point,barycentric=closest_triangle(self.positions[index],triangle)
                difference=self.positions[index]-point;distance=float(np.linalg.norm(difference))
                old_triangle=previous[face]
                crossing=segment_triangle(previous[index],self.positions[index]-(point-barycentric@old_triangle),old_triangle)
                if distance>=self.thickness and crossing is None:continue
                normal=np.cross(triangle[1]-triangle[0],triangle[2]-triangle[0]);norm=float(np.linalg.norm(normal))
                if norm<=1e-14:raise OwnedFault("singular_contact","Deformed cloth contact face is degenerate")
                normal/=norm
                if (previous[index]-barycentric@old_triangle)@normal<0:normal=-normal
                gap=float(difference@normal)-self.thickness
                if gap<0:contacts.append(((int(index),*map(int,face)),np.vstack((normal,-barycentric[:,None]*normal)),gap,"self/"+str(face_index)))
        return contacts

    def step(self,dt,forces,*,budget,iterations,tolerance,colliders=(),damping=0):
        if dt<=0 or iterations<=0 or tolerance<=0 or damping<0:raise OwnedFault("invalid_solver","XPBD time/work/tolerance domain")
        previous=self.positions.copy();forces=finite_array(forces,self.positions.shape)
        self.velocities*=math.exp(-damping*dt)
        self.velocities+=dt*self.inverse_mass[:,None]*forces
        self.positions+=dt*self.velocities
        for constraint in self.constraints:constraint.multiplier=0
        reactions=[];trace=[]
        for iteration in range(iterations):
            residual=0
            for constraint in self.constraints:
                budget.charge(work=128*len(constraint.indices))
                value,gradient=constraint.value_gradient(self.positions)
                indices=np.asarray(constraint.indices);weights=self.inverse_mass[indices]
                alpha=constraint.compliance/(dt*dt);denominator=float(np.sum(weights[:,None]*gradient*gradient))+alpha
                if denominator<=0:
                    if abs(value)>tolerance:raise OwnedFault("inconsistent_constraint","Pinned mechanical constraint cannot move")
                    continue
                delta=(-value-alpha*constraint.multiplier)/denominator
                self.positions[indices]+=weights[:,None]*gradient*delta
                constraint.multiplier+=delta
                residual=max(residual,abs(value+alpha*constraint.multiplier))
            contacts=self._contacts(previous,colliders,budget)
            for indices,gradient,gap,owner in contacts:
                indices=np.asarray(indices);weights=self.inverse_mass[indices]
                denominator=float(np.sum(weights[:,None]*gradient*gradient))
                if denominator<=0:raise OwnedFault("inconsistent_contact","Pinned geometry penetrates another pinned surface")
                multiplier=max(0,-gap/denominator)
                self.positions[indices]+=weights[:,None]*gradient*multiplier
                normal=gradient[0]/np.linalg.norm(gradient[0]);coefficients=gradient@normal
                relative=np.sum(coefficients[:,None]*(self.positions[indices]-previous[indices]),axis=0)
                tangent=relative-normal*float(relative@normal)
                norm=float(np.linalg.norm(tangent))
                if norm>0:
                    friction=min(norm/denominator,self.friction*multiplier)
                    self.positions[indices]-=weights[:,None]*coefficients[:,None]*(tangent*(friction/norm))
                reactions.append({"owner":owner,"indices":indices.tolist(),"normalImpulse":multiplier/dt,"normal":normal.tolist()})
                residual=max(residual,-gap)
            trace.append(residual)
            if residual<=tolerance:break
        self.velocities=(self.positions-previous)/dt
        if not np.isfinite(self.positions).all() or not np.isfinite(self.velocities).all():raise OwnedFault("nonfinite_dynamics","Actual integration left its numerical domain")
        return {"state":self.state(),"converged":trace[-1]<=tolerance,"residual":trace[-1],"iterations":len(trace),"trace":trace,"contacts":reactions}


def gmres(operator,right,*,budget,restart,maximum_iterations,tolerance):
    right=finite_array(right);answer=np.zeros_like(right);trace=[]
    if restart<=0 or maximum_iterations<=0 or tolerance<=0:raise OwnedFault("invalid_solver","Krylov resource/tolerance domain")
    for _ in range(maximum_iterations):
        residual=right-operator(answer);beta=float(np.linalg.norm(residual));trace.append(beta)
        if beta<=tolerance:return answer,True,trace
        basis=[residual/beta];h=np.zeros((restart+1,restart));best=answer
        for index in range(restart):
            budget.charge(work=len(right)*(index+1)*8)
            direction=operator(basis[index])
            for row in range(index+1):
                h[row,index]=np.dot(direction,basis[row]);direction-=h[row,index]*basis[row]
            # Reorthogonalization limits loss of orthogonality in stiff systems.
            for row in range(index+1):
                correction=np.dot(direction,basis[row]);h[row,index]+=correction;direction-=correction*basis[row]
            h[index+1,index]=np.linalg.norm(direction)
            target=np.zeros(index+2);target[0]=beta
            coefficients=np.linalg.lstsq(h[:index+2,:index+1],target,rcond=None)[0]
            best=answer+np.asarray(basis[:index+1]).T@coefficients
            if np.linalg.norm(target-h[:index+2,:index+1]@coefficients)<=tolerance:
                return best,True,trace
            if h[index+1,index]<=1e-14:break
            basis.append(direction/h[index+1,index])
        answer=best
    return answer,False,trace


def periodic_shooting(cycle,initial,*,budget,maximum_iterations,tolerance,difference_step,krylov_restart,krylov_iterations,fixed=None):
    """Solve Phi_T(x)=x against the actual nonlinear cycle, retaining residuals."""
    state=finite_array(initial).copy();fixed={} if fixed is None else dict(fixed);trace=[]
    def residual(value):
        returned,receipt=cycle(value)
        returned=finite_array(returned,state.shape)
        delta=returned-value
        for index,expected in fixed.items():delta[int(index)]=value[int(index)]-float(expected)
        return delta,receipt
    for iteration in range(maximum_iterations):
        error,receipt=residual(state);norm=float(np.linalg.norm(error,ord=np.inf))
        trace.append({"iteration":iteration,"closureResidual":norm,"cycle":receipt})
        if norm<=tolerance:return {"initial":state,"converged":True,"trace":trace,"closureResidual":norm}
        def product(direction):
            size=float(np.linalg.norm(direction))
            if size==0:return np.zeros_like(direction)
            step=difference_step*max(1,float(np.linalg.norm(state)))/size
            positive,_=residual(state+step*direction);negative,_=residual(state-step*direction)
            return (positive-negative)/(2*step)
        delta,solved,krylov=gmres(product,-error,budget=budget,restart=krylov_restart,maximum_iterations=krylov_iterations,tolerance=tolerance/10)
        trace[-1]["linearSolve"]={"converged":solved,"residuals":krylov}
        accepted=False
        for level in range(16):
            proposal=state+delta*(.5**level)
            changed,_=residual(proposal)
            if np.linalg.norm(changed)<np.linalg.norm(error):state=proposal;accepted=True;break
        if not accepted:break
    error,receipt=residual(state)
    return {"initial":state,"converged":False,"trace":trace,"closureResidual":float(np.linalg.norm(error,ord=np.inf)),
        "lastCycle":receipt,"status":"periodic-boundary-not-yet-satisfied"}


def timeline(joints,rotations,root_positions,times,*,duration,cloth=(),source_pins=()):
    """Retain independently editable native channels on the actual exact clock."""
    times=[exact_time(time) for time in times];duration=exact_time(duration)
    rotations=finite_array(rotations,(len(times),len(joints),4));root_positions=finite_array(root_positions,(len(times),3))
    if not times or times[0]!=0 or any(b<=a for a,b in zip(times,times[1:])) or times[-1]>duration:
        raise OwnedFault("invalid_clock","Native animation samples require a monotone exact clock")
    clock=lambda value:{"numerator":value.numerator,"denominator":value.denominator}
    channels=[]
    for index,joint in enumerate(joints):
        values=np.asarray([quaternion(q) for q in rotations[:,index]])
        for frame in range(1,len(values)):
            if values[frame-1]@values[frame]<0:values[frame]=-values[frame]
        channels.append({"target":{"kind":"joint","id":joint["id"]},"path":"rotation","interpolation":"LINEAR","samples":values.tolist()})
        if joint.get("parent") is None:
            translations=root_positions+finite_array(joint["translation"],(3,))
            channels.append({"target":{"kind":"joint","id":joint["id"]},"path":"translation","interpolation":"LINEAR","samples":translations.tolist()})
    retained_cloth=[]
    for field in cloth:
        values=finite_array(field["positions"])
        if field.get("space")!="world" or field.get("deformation")!="final" or not field.get("component") or values.ndim!=3 or values.shape[0]!=len(times) or values.shape[2]!=3:
            raise OwnedFault("invalid_deformation","Retained cloth must explicitly contain final world-space vertices on the exact native clock")
        retained_cloth.append({**field,"positions":values.tolist()})
    if len({field["component"] for field in retained_cloth})!=len(retained_cloth):
        raise OwnedFault("invalid_deformation","A component has more than one authoritative cloth trajectory")
    return {"duration":clock(duration),"times":[clock(time) for time in times],"channels":channels,"cloth":retained_cloth,
        "units":{"position":"m","time":"s","rotation":"unit-quaternion-xyzw"},"sourcePins":list(source_pins),"nativeStateRetained":True}
