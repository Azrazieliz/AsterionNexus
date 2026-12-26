//! Reusable native acoustic FFT analysis plan. Stores only deterministic
//! transform/window coefficients and working buffers; never retains or
//! synthesizes a melody. Exact phase recurrence matches the scalar reference.
use crate::Result;

pub(crate) struct AcousticSpectrum {
    size:usize,
    swaps:Vec<(usize,usize)>,
    twiddles:Vec<(f64,f64)>,
    hann:Vec<f64>,
    real:Vec<f64>,
    imaginary:Vec<f64>,
}
impl AcousticSpectrum {
    pub(crate) fn workspace_bytes(size:usize)->Result<u64>{
        if size<2||!size.is_power_of_two(){return Err("E_SHAPE: actual radix-two acoustic transform".into());}
        // Worst case half as many swaps as elements; all levels' twiddles
        // sum to size-1. Include one output row and allocation overhead.
        (size as u64).checked_mul(56).and_then(|n|n.checked_add(4096)).ok_or_else(||"E_LIMIT: acoustic transform workspace".into())
    }
    pub(crate) fn new(size:usize,charge:&dyn Fn(u64)->Result<()>)->Result<Self>{
        Self::workspace_bytes(size)?;
        let mut swaps=Vec::new();swaps.try_reserve_exact(size/2)?;
        let mut reversed=0usize;
        for at in 1..size{
            charge(1)?;
            let mut bit=size>>1;
            while reversed&bit!=0{reversed^=bit;bit>>=1;}
            reversed^=bit;
            if at<reversed{swaps.push((at,reversed));}
        }
        let mut twiddles=Vec::new();twiddles.try_reserve_exact(size-1)?;
        let mut width=2;
        loop{
            let angle=-std::f64::consts::TAU/width as f64;
            let(cos,sin)=(libm::cos(angle),libm::sin(angle));
            let(mut wr,mut wi)=(1.,0.);
            for _ in 0..width/2{
                charge(8)?;
                twiddles.push((wr,wi));
                // Identical scalar recurrence; all blocks of this transform
                // use these exact coefficients in the original order.
                let next=wr*cos-wi*sin;wi=wr*sin+wi*cos;wr=next;
            }
            if width==size{break;}
            width=width.checked_mul(2).ok_or("E_LIMIT: acoustic transform extent")?;
        }
        let mut hann=Vec::new();hann.try_reserve_exact(size)?;
        for index in 0..size{
            charge(16)?;
            hann.push(0.5-0.5*libm::cos(std::f64::consts::TAU*index as f64/size as f64));
        }
        Ok(Self{size,swaps,twiddles,hann,real:vec![0.;size],imaginary:vec![0.;size]})
    }
    pub(crate) fn powers(&mut self,input:&[f64],rate:u32,charge:&dyn Fn(u64)->Result<()>)->Result<Vec<f64>>{
        let n=self.size;
        if input.len()>n||rate==0{return Err("E_SHAPE: actual acoustic window extent".into());}
        self.real.fill(0.);self.imaginary.fill(0.);
        charge(n as u64*2)?;
        let mut weight_square=0.;
        for(index,&sample)in input.iter().enumerate(){
            charge(5)?;
            if !sample.is_finite(){return Err("E_NUMERIC: original acoustic samples must be finite".into());}
            let w=self.hann[index];self.real[index]=sample*w;weight_square+=w*w;
        }
        if weight_square<=0.{return Err("E_RANGE: acoustic window contains no nonzero window support".into());}
        for &(a,z) in &self.swaps{charge(4)?;self.real.swap(a,z);self.imaginary.swap(a,z);}
        let mut width=2;let mut offset=0;
        loop{
            let weights=&self.twiddles[offset..offset+width/2];
            for start in(0..n).step_by(width){
                // Cancellation granularity is one actual butterfly block,
                // or chunks within a large final block. No prepaid future work.
                for (k,&(wr,wi))in weights.iter().enumerate(){
                    charge(12)?;
                    let a=start+k;let z=a+width/2;
                    let tr=wr*self.real[z]-wi*self.imaginary[z];let ti=wr*self.imaginary[z]+wi*self.real[z];
                    self.real[z]=self.real[a]-tr;self.imaginary[z]=self.imaginary[a]-ti;
                    self.real[a]+=tr;self.imaginary[a]+=ti;
                }
            }
            offset+=width/2;
            if width==n{break;}
            width=width.checked_mul(2).ok_or("E_LIMIT: acoustic transform extent")?;
        }
        let normalization=f64::from(rate)*weight_square;
        let mut result=Vec::with_capacity(n/2+1);
        for index in 0..=n/2{
            charge(8)?;
            let factor=if index==0||index==n/2{1.}else{2.};
            let value=factor*(self.real[index]*self.real[index]+self.imaginary[index]*self.imaginary[index])/normalization;
            if !value.is_finite(){return Err("E_NUMERIC: finite actual spectral power".into());}
            result.push(value);
        }
        Ok(result)
    }
}

#[cfg(test)]mod tests{
    use super::*;
    use std::cell::Cell;
    fn reference(input:&[f64],size:usize,rate:u32,work:&Cell<u64>)->Vec<f64>{
        let mut real=vec![0.;size];let mut imaginary=vec![0.;size];let mut weight_square=0.;
        for(index,&sample)in input.iter().enumerate(){
            work.set(work.get()+12);
            let w=0.5-0.5*libm::cos(std::f64::consts::TAU*index as f64/size as f64);
            real[index]=sample*w;weight_square+=w*w;
        }
        let mut reversed=0usize;
        for at in 1..size{
            work.set(work.get()+1);
            let mut bit=size>>1;while reversed&bit!=0{reversed^=bit;bit>>=1;}reversed^=bit;
            if at<reversed{real.swap(at,reversed);imaginary.swap(at,reversed);}
        }
        let mut width=2;loop{
            let angle=-std::f64::consts::TAU/width as f64;let(cos,sin)=(libm::cos(angle),libm::sin(angle));
            for start in(0..size).step_by(width){let(mut wr,mut wi)=(1.,0.);for k in 0..width/2{
                work.set(work.get()+20);
                let a=start+k;let z=a+width/2;let tr=wr*real[z]-wi*imaginary[z];let ti=wr*imaginary[z]+wi*real[z];
                real[z]=real[a]-tr;imaginary[z]=imaginary[a]-ti;real[a]+=tr;imaginary[a]+=ti;
                let next=wr*cos-wi*sin;wi=wr*sin+wi*cos;wr=next;
            }}
            if width==size{break;}width*=2;
        }
        (0..=size/2).map(|i|{
            work.set(work.get()+8);
            let factor=if i==0||i==size/2{1.}else{2.};
            factor*(real[i]*real[i]+imaginary[i]*imaginary[i])/(f64::from(rate)*weight_square)
        }).collect()
    }
    #[test]fn repeated_full_and_partial_windows_match_scalar_bits_with_less_work()->Result<()>{
        let size=1024;let old=Cell::new(0);let new=Cell::new(0);
        let charge=|w|{new.set(new.get()+w);Ok(())};
        let mut plan=AcousticSpectrum::new(size,&charge)?;
        for (window,n) in [1024,1024,839,503,2,1024,1001,1024].into_iter().enumerate(){
            let input=(0..n).map(|i|((i*37+window*11)%113)as f64/56.-1.).collect::<Vec<_>>();
            let a=reference(&input,size,48000,&old);
            let z=plan.powers(&input,48000,&charge)?;
            assert!(a.iter().zip(z).all(|(a,z)|a.to_bits()==z.to_bits()));
        }
        assert!(new.get()*10<old.get()*8,"planned work {} scalar {}",new.get(),old.get());
        println!("acoustic planned work {} scalar {}",new.get(),old.get());
        Ok(())
    }
}
